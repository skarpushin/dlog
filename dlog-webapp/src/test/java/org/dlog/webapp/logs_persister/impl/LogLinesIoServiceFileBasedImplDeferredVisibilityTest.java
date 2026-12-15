package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 * expiry millisecond, so the boundary scenario stays covered - this was verified against the
 * unfixed code, which failed ~40% of iterations at these timings. Each iteration shrinks from ~2-4s
 * to well under a second, keeping the whole sweep within a few seconds.
 */
class LogLinesIoServiceFileBasedImplDeferredVisibilityTest {

  private static final int ITERATIONS = 12;

  /** Same 1:1 max-age/polling ratio as the production window; verified to still catch the bug. */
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
          dumpDiagnostics(io, dir);
        } else if (!List.of("single", "batched").equals(messages)) {
          failures++;
          System.out.println(
              "=== WRONG ORDER at iteration " + iteration + ": " + messages + " ===");
          dumpDiagnostics(io, dir);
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

  /** Polls until 2 messages are readable; prints progress every ~1s; null on timeout. */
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

  private void dumpDiagnostics(LogLinesIoServiceFileBasedImpl io, Path dir) {
    try {
      System.out.println("--- files on disk ---");
      for (String line : listFiles(dir)) {
        System.out.println("  " + line);
      }

      Object[] shards = (Object[]) field(io, "shards");
      int shardIdx = org.dlog.webapp.utils.TraceIdShards.shardFor("trace-x", shards.length);
      Object shard = shards[shardIdx];
      System.out.println("--- shard " + shardIdx + " of " + shards.length + " (trace-x) ---");

      Object postponedClose = field(shard, "postponedClose");
      Object items = field(postponedClose, "items");
      System.out.println(
          "KeyedDebouncingCaller.maxAgeMillis="
              + field(postponedClose, "maxAgeMillis")
              + " processingIntervalMillis="
              + field(postponedClose, "processingIntervalMillis")
              + " lastProcessedAt="
              + field(postponedClose, "lastProcessedAt")
              + " items="
              + describeItems((Map<?, ?>) items));

      Object trigger = field(shard, "postponedCloseTrigger");
      Thread thread = (Thread) field(trigger, "thread");
      System.out.println(
          "IdleTrigger: thread="
              + thread.getName()
              + " alive="
              + thread.isAlive()
              + " state="
              + thread.getState()
              + " expiresAt="
              + field(trigger, "expiresAt")
              + " processedAt="
              + field(trigger, "processedAt")
              + " millisToAdd="
              + field(trigger, "millisToAdd")
              + " poolingPeriodMs="
              + field(trigger, "poolingPeriodMs")
              + " now="
              + System.currentTimeMillis());
      StackTraceElement[] stack = thread.getStackTrace();
      System.out.println("IdleTrigger thread stack (" + stack.length + " frames):");
      for (StackTraceElement e : stack) {
        System.out.println("    at " + e);
      }

      Object outCache = field(shard, "outCache");
      int cachedStreams = ((com.google.common.cache.Cache<?, ?>) outCache).asMap().size();
      System.out.println("outCache.asMap().size()=" + cachedStreams);
    } catch (Exception e) {
      System.out.println("diagnostics failed: " + e);
    }
  }

  private String describeItems(Map<?, ?> items) {
    StringBuilder sb = new StringBuilder();
    for (Map.Entry<?, ?> entry : items.entrySet()) {
      sb.append(entry.getKey()).append(" -> {");
      try {
        Object delayedItem = entry.getValue();
        sb.append("expiresAt=").append(field(delayedItem, "expiresAt"));
        sb.append(", subjectClass=").append(field(delayedItem, "subject").getClass().getName());
      } catch (Exception e) {
        sb.append("err=").append(e);
      }
      sb.append("}; ");
    }
    return sb.toString();
  }

  private List<String> listFiles(Path dir) {
    List<String> ret = new ArrayList<>();
    if (!Files.isDirectory(dir)) {
      ret.add("<dir missing>");
      return ret;
    }
    try (var stream = Files.newDirectoryStream(dir)) {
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
        for (int i = 0; i < read; i++) {
          if (buffer[i] == '\n') {
            lines++;
          }
        }
      }
      return lines;
    } catch (Exception e) {
      return -1;
    }
  }

  private byte[] tailBytes(Path path, int n) {
    try {
      long size = Files.size(path);
      int len = (int) Math.min(n, size);
      byte[] ret = new byte[len];
      try (InputStream is = Files.newInputStream(path)) {
        long skip = size - len;
        while (skip > 0) {
          skip -= is.skip(skip);
        }
        int off = 0;
        while (off < len) {
          int read = is.read(ret, off, len - off);
          if (read < 0) {
            break;
          }
          off += read;
        }
      }
      return ret;
    } catch (Exception e) {
      return null;
    }
  }

  private static Object field(Object target, String name) throws Exception {
    Class<?> c = target.getClass();
    while (c != null) {
      try {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
      } catch (NoSuchFieldException e) {
        c = c.getSuperclass();
      }
    }
    throw new NoSuchFieldException(name);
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
