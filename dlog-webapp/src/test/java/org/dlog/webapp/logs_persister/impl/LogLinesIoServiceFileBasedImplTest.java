package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.dlog.shared.dto.LogEventData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies that the sharded, batched write path of {@link LogLinesIoServiceFileBasedImpl} preserves
 * the per-trace JSONL format: what {@link LogLinesIoServiceFileBasedImpl#persistLogEvents(List)}
 * writes must come back through {@code pump} in order, one log event per line.
 *
 * <p>Streams are gzip-buffered and closed by deferred maintenance, so reads may briefly see empty
 * or truncated files; the assertions therefore pump with a deadline, which mirrors how the real
 * reader tolerates files that are still being written.
 *
 * <p>The deferred-close window is shortened to 200ms (same 1:1 max-age/polling ratio as the
 * production 2s/2s) so waits take milliseconds; the 15s pump deadline remains a pure safety net.
 */
class LogLinesIoServiceFileBasedImplTest {

  private static final Duration DEFERRED_CLOSE_MAX_AGE = Duration.ofMillis(200);
  private static final Duration DEFERRED_CLOSE_POLLING = Duration.ofMillis(200);

  @TempDir Path tempDir;

  private static LogEventData event(String traceId, String spanId, String message) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(traceId);
    ret.setSpanId(spanId);
    ret.setServiceName("svc");
    ret.setServiceVersion("1");
    ret.setMessage(message);
    return ret;
  }

  /** Pumps until the consumer collected {@code expectedCount} entries or the deadline expires. */
  private static <T> List<T> pumpUntil(
      LogLinesIoServiceFileBasedImpl io,
      String traceId,
      int expectedCount,
      Function<LogEventData, T> mapper)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + 15_000;
    List<T> collected = new ArrayList<>();
    while (System.currentTimeMillis() < deadline) {
      collected.clear();
      io.pump(traceId, dto -> collected.add(mapper.apply(dto)));
      if (collected.size() >= expectedCount) {
        return collected;
      }
      Thread.sleep(50);
    }
    throw new AssertionError(
        "expected " + expectedCount + " lines for trace " + traceId + " within deadline");
  }

  @Test
  void batchedPersistRoundTripsThroughPumpInOrder() throws Exception {
    LogLinesIoServiceFileBasedImpl io =
        new LogLinesIoServiceFileBasedImpl(
            tempDir.toString(), 4, DEFERRED_CLOSE_MAX_AGE, DEFERRED_CLOSE_POLLING);
    try {
      List<LogEventData> batch = new ArrayList<>();
      for (int i = 0; i < 10; i++) {
        batch.add(event("trace-a", "span-a" + i, "message " + i));
      }
      batch.add(event("trace-b", "span-b0", "other trace"));

      io.persistLogEvents(batch);

      List<String> traceA =
          pumpUntil(io, "trace-a", 10, dto -> dto.getSpanId() + ":" + dto.getMessage());
      List<String> traceB =
          pumpUntil(io, "trace-b", 1, dto -> dto.getSpanId() + ":" + dto.getMessage());

      for (int i = 0; i < 10; i++) {
        assertEquals("span-a" + i + ":message " + i, traceA.get(i));
      }
      assertEquals(10, traceA.size());
      assertEquals(List.of("span-b0:other trace"), traceB);
    } finally {
      io.deleteAll();
    }
  }

  @Test
  void singleEventPersistAndBatchPersistAreEquivalent() throws Exception {
    LogLinesIoServiceFileBasedImpl io =
        new LogLinesIoServiceFileBasedImpl(
            tempDir.toString(), 2, DEFERRED_CLOSE_MAX_AGE, DEFERRED_CLOSE_POLLING);
    try {
      io.persistLogEvent(event("trace-x", "span-x1", "single"));
      io.persistLogEvents(List.of(event("trace-x", "span-x2", "batched")));

      List<String> messages = pumpUntil(io, "trace-x", 2, LogEventData::getMessage);

      assertEquals(List.of("single", "batched"), messages);
    } finally {
      io.deleteAll();
    }
  }

  @Test
  void eventsOfOneTraceLandInOneTraceFile() throws Exception {
    LogLinesIoServiceFileBasedImpl io =
        new LogLinesIoServiceFileBasedImpl(
            tempDir.toString(), 3, DEFERRED_CLOSE_MAX_AGE, DEFERRED_CLOSE_POLLING);
    try {
      List<LogEventData> batch = new ArrayList<>();
      for (int i = 0; i < 6; i++) {
        batch.add(event("one-trace", "span-" + i, "m" + i));
      }
      io.persistLogEvents(batch);

      // Line format is unchanged: one JSON object per line, so every persisted event pumps back
      List<String> spanIds = pumpUntil(io, "one-trace", 6, LogEventData::getSpanId);
      assertEquals(6, spanIds.size());
      assertTrue(spanIds.stream().allMatch(id -> id.startsWith("span-")));
    } finally {
      io.deleteAll();
    }
  }

  @Test
  void deleteReturnsTotalSizeOfRemovedFiles() throws Exception {
    LogLinesIoServiceFileBasedImpl io = new LogLinesIoServiceFileBasedImpl(tempDir.toString());
    try {
      // a trace may have several shard files: traceId, traceId_1, ...
      Files.write(tempDir.resolve("t1"), new byte[100]);
      Files.write(tempDir.resolve("t1_1"), new byte[50]);

      assertEquals(150, io.delete("t1"));
      assertFalse(Files.exists(tempDir.resolve("t1")));
      assertFalse(Files.exists(tempDir.resolve("t1_1")));

      // nothing left to delete
      assertEquals(0, io.delete("t1"));
      // unknown trace never had files
      assertEquals(0, io.delete("unknown"));
    } finally {
      io.deleteAll();
    }
  }

  @Test
  void deleteReturnsSizeOfActuallyPersistedTraceFile() throws Exception {
    LogLinesIoServiceFileBasedImpl io =
        new LogLinesIoServiceFileBasedImpl(
            tempDir.toString(), 2, DEFERRED_CLOSE_MAX_AGE, DEFERRED_CLOSE_POLLING);
    try {
      io.persistLogEvent(event("trace-z", "span-z1", "sized"));
      pumpUntil(io, "trace-z", 1, LogEventData::getSpanId);

      long expectedSize = Files.size(tempDir.resolve("trace-z"));
      assertTrue(expectedSize > 0);
      assertEquals(expectedSize, io.delete("trace-z"));
      assertFalse(Files.exists(tempDir.resolve("trace-z")));
    } finally {
      io.deleteAll();
    }
  }
}
