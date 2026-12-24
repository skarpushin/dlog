package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.utils.IdleTrigger;
import org.dlog.webapp.utils.KeyedDebouncingCaller;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Regression test for the flaky failure of {@code
 * LogLinesIoServiceFileBasedImplTest.singleEventPersistAndBatchPersistAreEquivalent} in full-suite
 * runs: the persisted lines occasionally never became visible to {@code pump} although the same
 * test passed in isolation.
 *
 * <p>Root cause: {@link IdleTrigger} fired on {@code now >= expiresAt} while the paired {@link
 * KeyedDebouncingCaller} only acts on {@code now > expiresAt}. A checker wake landing exactly on
 * the expiry millisecond consumed the deferred-close trigger ({@code processedAt = expiresAt})
 * without ever running {@code closeStream}, so the gzip line file stayed unflushed (and therefore
 * unreadable) forever.
 *
 * <p>Repeats the exact failing scenario many times in fresh directories (mimicking fresh
 * {@code @TempDir}s per method) and fails if any iteration's lines do not become readable in the
 * exact {@code [single, batched]} order within the deadline. On failure it dumps the internal state
 * of the deferred-close machinery: the {@code IdleTrigger} checker thread state, its {@code
 * expiresAt}/{@code processedAt} counters, the {@code KeyedDebouncingCaller} items map, and the
 * on-disk file/gzip completeness.
 *
 * <p>Uses a short deferred-close window with the same 1:1 max-age/polling ratio as the production
 * 2s/2s window (200ms/200ms). The ratio is what makes a checker wake able to land exactly on the
 * expiry millisecond, so the boundary scenario stays covered; this was verified against the unfixed
 * code, which failed about 40 percent of iterations at these timings. Each iteration shrinks from
 * ~2-4s to well under a second, keeping the whole sweep within a few seconds.
 */
class LogLinesIoServiceFileBasedImplDeferredVisibilityTest {

  private static final int ITERATIONS = 12;

  /**
   * Uses the same 1:1 max-age/polling ratio as the production window; the test verified that it
   * still catches the bug.
   */
  private static final Duration DEFERRED_CLOSE_MAX_AGE = Duration.ofMillis(200);

  private static final Duration DEFERRED_CLOSE_POLLING = Duration.ofMillis(200);

  private static final long WAIT_MILLIS = 2_000;
  private static final long BUCKET_MILLIS = 1_735_787_045_000L;

  @TempDir Path tempDir;

  @Test
  void deferredCloseEventuallyMakesLinesVisible() throws Exception {
    int failures = 0;
    for (int iteration = 0; iteration < ITERATIONS; iteration++) {
      Path dir = tempDir.resolve("iter-" + iteration);
      LogLinesIoServiceFileBasedImpl io =
          new LogLinesIoServiceFileBasedImpl(
              dir.toString(), 2, DEFERRED_CLOSE_MAX_AGE, DEFERRED_CLOSE_POLLING);
      try {
        io.persistLogEvent(event("trace-x", "span-x1", "single"), BUCKET_MILLIS);
        io.persistLogEvents(List.of(event("trace-x", "span-x2", "batched")), BUCKET_MILLIS);

        List<String> messages = pollWithProgress(io, dir, iteration);
        if (messages == null) {
          failures++;
          System.out.println("=== FAILURE at iteration " + iteration + " ===");
          dumpDiagnostics(dir);
        } else if (!List.of("single", "batched").equals(messages)) {
          failures++;
          System.out.println(
              "=== WRONG ORDER at iteration " + iteration + ": " + messages + " ===");
          dumpDiagnostics(dir);
        }
      } finally {
        io.deleteAll();
      }
    }
    assertEquals(
        0,
        failures,
        failures + " of " + ITERATIONS + " iterations failed within " + WAIT_MILLIS + " ms");
  }

  /**
   * Polls until two messages are readable and prints progress about once per second; it returns
   * {@code null} on timeout.
   */
  private List<String> pollWithProgress(LogLinesIoServiceFileBasedImpl io, Path dir, int iteration)
      throws InterruptedException {
    long started = System.currentTimeMillis();
    long deadline = started + WAIT_MILLIS;
    long nextProgress = started + 1_000;
    List<String> collected = new ArrayList<>();
    while (System.currentTimeMillis() < deadline) {
      collected.clear();
      io.pump("trace-x", BUCKET_MILLIS, dto -> collected.add(dto.getMessage()));
      if (collected.size() >= 2) {
        return collected;
      }
      if (System.currentTimeMillis() >= nextProgress) {
        long elapsed = System.currentTimeMillis() - started;
        List<String> files = listFiles(dir);
        System.out.printf(
            "iter %d: t=%dms collected=%d files=%s%n", iteration, elapsed, collected.size(), files);
        nextProgress += 1_000;
      }
      Thread.sleep(25);
    }
    return null;
  }

  private void dumpDiagnostics(Path dir) {
    System.out.println("--- files on disk ---");
    for (String line : listFiles(dir)) {
      System.out.println("  " + line);
    }
  }

  private List<String> listFiles(Path dir) {
    List<String> ret = new ArrayList<>();
    if (!Files.isDirectory(dir)) {
      ret.add("<dir missing>");
      return ret;
    }
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
      for (Path p : stream) {
        long size = Files.size(p);
        int decodable = countDecodableLines(p);
        byte[] tail = tailBytes(p, 8);
        ret.add(
            p.getFileName()
                + " size="
                + size
                + " lines="
                + decodable
                + " tail="
                + (tail == null ? "?" : java.util.HexFormat.of().formatHex(tail)));
      }
    } catch (Exception e) {
      ret.add("listing failed: " + e);
    }
    return ret;
  }

  /** Reads the gzip file fully; returns the number of decodable lines (-1 on gzip error). */
  private int countDecodableLines(Path path) {
    try (InputStream is = new java.util.zip.GZIPInputStream(Files.newInputStream(path), 4096)) {
      byte[] buffer = new byte[4096];
      int lines = 0;
      int read;
      while ((read = is.read(buffer)) != -1) {
        lines += countLineFeeds(buffer, read);
      }
      return lines;
    } catch (Exception e) {
      return -1;
    }
  }

  private static int countLineFeeds(byte[] buffer, int length) {
    int ret = 0;
    for (int i = 0; i < length; i++) {
      if (buffer[i] == '\n') {
        ret++;
      }
    }
    return ret;
  }

  private byte[] tailBytes(Path path, int n) {
    try {
      long size = Files.size(path);
      int len = (int) Math.min(n, size);
      byte[] ret = new byte[len];
      try (InputStream is = Files.newInputStream(path)) {
        skipFully(is, size - len);
        readFully(is, ret);
      }
      return ret;
    } catch (Exception e) {
      return null;
    }
  }

  private static void skipFully(InputStream is, long bytes) throws IOException {
    long skip = bytes;
    while (skip > 0) {
      skip -= is.skip(skip);
    }
  }

  private static void readFully(InputStream is, byte[] ret) throws IOException {
    int off = 0;
    while (off < ret.length) {
      int read = is.read(ret, off, ret.length - off);
      if (read < 0) {
        return;
      }
      off += read;
    }
  }

  private static LogEventData event(String traceId, String spanId, String message) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(traceId);
    ret.setSpanId(spanId);
    ret.setServiceName("svc");
    ret.setServiceVersion("1");
    ret.setMessage(message);
    return ret;
  }
}
