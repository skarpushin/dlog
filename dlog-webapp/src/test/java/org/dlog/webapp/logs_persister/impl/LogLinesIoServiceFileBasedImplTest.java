package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.utils.StorageSize;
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

  private static final long BUCKET_MILLIS = Instant.parse("2025-01-02T03:04:05Z").toEpochMilli();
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
      long bucketMillis,
      int expectedCount,
      Function<LogEventData, T> mapper)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + 15_000;
    List<T> collected = new ArrayList<>();
    while (System.currentTimeMillis() < deadline) {
      collected.clear();
      io.pump(traceId, bucketMillis, dto -> collected.add(mapper.apply(dto)));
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

      io.persistLogEvents(batch, BUCKET_MILLIS);

      List<String> traceA =
          pumpUntil(
              io, "trace-a", BUCKET_MILLIS, 10, dto -> dto.getSpanId() + ":" + dto.getMessage());
      List<String> traceB =
          pumpUntil(
              io, "trace-b", BUCKET_MILLIS, 1, dto -> dto.getSpanId() + ":" + dto.getMessage());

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
      io.persistLogEvent(event("trace-x", "span-x1", "single"), BUCKET_MILLIS);
      io.persistLogEvents(List.of(event("trace-x", "span-x2", "batched")), BUCKET_MILLIS);

      List<String> messages = pumpUntil(io, "trace-x", BUCKET_MILLIS, 2, LogEventData::getMessage);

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
      io.persistLogEvents(batch, BUCKET_MILLIS);

      // Line format is unchanged: one JSON object per line, so every persisted event pumps back
      List<String> spanIds = pumpUntil(io, "one-trace", BUCKET_MILLIS, 6, LogEventData::getSpanId);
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
      Path traceDir =
          LogLinesIoServiceFileBasedImpl.bucketDir(tempDir.toString(), "t1", BUCKET_MILLIS);
      Files.createDirectories(traceDir);
      Files.write(traceDir.resolve("t1"), new byte[100]);
      Files.write(traceDir.resolve("t1_1"), new byte[50]);

      assertEquals(
          StorageSize.allocatedBytes(traceDir.resolve("t1"))
              + StorageSize.allocatedBytes(traceDir.resolve("t1_1")),
          io.delete("t1", BUCKET_MILLIS));
      assertFalse(Files.exists(traceDir.resolve("t1")));
      assertFalse(Files.exists(traceDir.resolve("t1_1")));

      // nothing left to delete
      assertEquals(0, io.delete("t1", BUCKET_MILLIS));
      // unknown trace never had files
      assertEquals(0, io.delete("unknown", BUCKET_MILLIS));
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
      io.persistLogEvent(event("trace-z", "span-z1", "sized"), BUCKET_MILLIS);
      pumpUntil(io, "trace-z", BUCKET_MILLIS, 1, LogEventData::getSpanId);

      Path traceFile =
          LogLinesIoServiceFileBasedImpl.bucketDir(tempDir.toString(), "trace-z", BUCKET_MILLIS)
              .resolve("trace-z");
      long expectedSize = StorageSize.allocatedBytes(traceFile);
      assertTrue(expectedSize > 0);
      assertEquals(expectedSize, io.delete("trace-z", BUCKET_MILLIS));
      assertFalse(Files.exists(traceFile));
    } finally {
      io.deleteAll();
    }
  }

  @Test
  void reportsAllocatedBytesAfterDeferredClose() throws Exception {
    List<Long> reportedBytes = new CopyOnWriteArrayList<>();
    LogLinesIoServiceFileBasedImpl io =
        new LogLinesIoServiceFileBasedImpl(
            tempDir.toString(),
            2,
            DEFERRED_CLOSE_MAX_AGE,
            DEFERRED_CLOSE_POLLING,
            reportedBytes::add);
    Path traceFile =
        LogLinesIoServiceFileBasedImpl.bucketDir(tempDir.toString(), "trace-close", BUCKET_MILLIS)
            .resolve("trace-close");
    try {
      io.persistLogEvent(event("trace-close", "span-1", "close"), BUCKET_MILLIS);

      waitForReports(reportedBytes, 1);

      assertEquals(List.of(StorageSize.allocatedBytes(traceFile)), reportedBytes);
    } finally {
      io.deleteAll();
    }
  }

  @Test
  void reportsRolloverFilesSeparately() throws Exception {
    List<Long> reportedBytes = new CopyOnWriteArrayList<>();
    LogLinesIoServiceFileBasedImpl io =
        new LogLinesIoServiceFileBasedImpl(
            tempDir.toString(),
            2,
            DEFERRED_CLOSE_MAX_AGE,
            DEFERRED_CLOSE_POLLING,
            reportedBytes::add);
    Path traceDir =
        LogLinesIoServiceFileBasedImpl.bucketDir(tempDir.toString(), "trace-roll", BUCKET_MILLIS);
    try {
      io.persistLogEvent(event("trace-roll", "span-1", "first"), BUCKET_MILLIS);
      waitForReports(reportedBytes, 1);
      io.persistLogEvent(event("trace-roll", "span-2", "second"), BUCKET_MILLIS);
      waitForReports(reportedBytes, 2);

      assertEquals(
          List.of(
              StorageSize.allocatedBytes(traceDir.resolve("trace-roll")),
              StorageSize.allocatedBytes(traceDir.resolve("trace-roll_1"))),
          reportedBytes);
    } finally {
      io.deleteAll();
    }
  }

  @Test
  void reportsZeroWhenFileIsDeletedBeforeStreamClose() throws Exception {
    List<Long> reportedBytes = new CopyOnWriteArrayList<>();
    LogLinesIoServiceFileBasedImpl io =
        new LogLinesIoServiceFileBasedImpl(
            tempDir.toString(),
            2,
            DEFERRED_CLOSE_MAX_AGE,
            DEFERRED_CLOSE_POLLING,
            reportedBytes::add);
    Path traceFile =
        LogLinesIoServiceFileBasedImpl.bucketDir(tempDir.toString(), "trace-gone", BUCKET_MILLIS)
            .resolve("trace-gone");
    try {
      io.persistLogEvent(event("trace-gone", "span-1", "deleted"), BUCKET_MILLIS);
      Files.delete(traceFile);

      waitForReports(reportedBytes, 1);

      assertEquals(List.of(0L), reportedBytes);
    } finally {
      io.deleteAll();
    }
  }

  private static void waitForReports(List<Long> reportedBytes, int expectedCount)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + 5_000;
    while (reportedBytes.size() < expectedCount && System.currentTimeMillis() < deadline) {
      Thread.sleep(25);
    }
    assertEquals(expectedCount, reportedBytes.size());
  }

  @Test
  void bucketDirectoryUsesUtcDateAndRawTracePrefix() {
    long justAfterMidnightInUtc = Instant.parse("2025-01-02T00:30:00Z").toEpochMilli();

    assertEquals(
        tempDir.resolve("2025-01-02").resolve("Ab"),
        LogLinesIoServiceFileBasedImpl.bucketDir(
            tempDir.toString(), "AbC123", justAfterMidnightInUtc));
    assertEquals(
        tempDir.resolve("2025-01-02").resolve("x"),
        LogLinesIoServiceFileBasedImpl.bucketDir(tempDir.toString(), "x", justAfterMidnightInUtc));
    assertEquals(
        tempDir.resolve("2025-01-02").resolve("_"),
        LogLinesIoServiceFileBasedImpl.bucketDir(tempDir.toString(), " ", justAfterMidnightInUtc));
  }

  @Test
  void pumpsTraceFileFamiliesFromSeparateBuckets() throws Exception {
    LogLinesIoServiceFileBasedImpl io =
        new LogLinesIoServiceFileBasedImpl(
            tempDir.toString(), 2, DEFERRED_CLOSE_MAX_AGE, DEFERRED_CLOSE_POLLING);
    long laterBucket = Instant.parse("2025-01-03T03:04:05Z").toEpochMilli();
    try {
      io.persistLogEvent(event("trace-old", "span-old", "old bucket"), BUCKET_MILLIS);
      io.persistLogEvent(event("trace-old", "span-new", "new bucket"), laterBucket);

      List<String> oldBucket =
          pumpUntil(io, "trace-old", BUCKET_MILLIS, 1, LogEventData::getMessage);
      List<String> newBucket = pumpUntil(io, "trace-old", laterBucket, 1, LogEventData::getMessage);

      assertEquals(List.of("old bucket"), oldBucket);
      assertEquals(List.of("new bucket"), newBucket);
    } finally {
      io.deleteAll();
    }
  }
}
