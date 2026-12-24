package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.utils.StorageSize;
import org.dlog.webapp.utils.TraceIdShards;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Regression test for the safety net closing streams that leave {@code outCache} without the
 * deferred close having run.
 *
 * <p>Normally the deferred close ({@link org.dlog.webapp.utils.KeyedDebouncingCaller} via {@code
 * closeStream}) closes a stream at most {@code maxAge} after its last write - well before the 3s
 * {@code expireAfterAccess} of the stream cache - and removes the entry from the cache when it
 * does. The only way an entry can leave the cache unclosed is when KeyedDebouncingCaller drops the
 * pending close item (pending-items cap eviction under sustained handler failure at high ingest).
 * Such a leaked stream used to keep its file handle open until GC and its unflushed gzip tail kept
 * the last lines invisible to {@code pump}.
 *
 * <p>Exercises the leak path by suspending the deferred close (huge maxAge), letting the cached
 * stream go idle past {@code expireAfterAccess}, and causing cache maintenance the way later
 * traffic does, through writes into the same stream cache: the removal listener must close the
 * stream and make the buffered lines readable.
 */
class LogLinesIoServiceFileBasedImplEvictedStreamTest {

  /**
   * The max age is longer than the test duration, so the deferred close never fires during the
   * test.
   */
  private static final Duration DEFERRED_CLOSE_MAX_AGE = Duration.ofSeconds(60);

  private static final Duration DEFERRED_CLOSE_POLLING = Duration.ofMillis(200);

  /**
   * The stream cache expires entries after this idle time, hardcoded as {@code expireAfterAccess}
   * in the Shard constructor, so the test must idle longer.
   */
  private static final long CACHE_TTL_MILLIS = 3_000;

  private static final long BUCKET_MILLIS = 1_735_787_045_000L;

  @TempDir Path tempDir;

  @Test
  void streamEvictedFromCacheWithoutDeferredCloseIsClosedBySafetyNet() throws Exception {
    List<Long> reportedBytes = new ArrayList<>();
    LogLinesIoServiceFileBasedImpl io =
        new LogLinesIoServiceFileBasedImpl(
            tempDir.toString(),
            2,
            DEFERRED_CLOSE_MAX_AGE,
            DEFERRED_CLOSE_POLLING,
            reportedBytes::add);
    try {
      // Small payloads stay inside the GZIPOutputStream buffer, so without a close the file only
      // contains the gzip header and pump reads zero lines
      io.persistLogEvents(
          List.of(event("leaky", "span-1", "buffered-1"), event("leaky", "span-2", "buffered-2")),
          BUCKET_MILLIS);

      Thread.sleep(CACHE_TTL_MILLIS + 500); // let the entry go idle past expireAfterAccess

      // No cache op happened while the entry idled, so Guava's maintenance (and thus the removal
      // listener) has not run yet. A write runs the maintenance for the part of the cache it
      // lands in, and the cache keeps its entries in four such parts: writing many other traces
      // of the same shard makes sure the part of the leaky stream is among them.
      for (String otherTrace : otherTracesInTheShardOf("leaky", 64)) {
        io.persistLogEvents(List.of(event(otherTrace, "span-1", "unrelated")), BUCKET_MILLIS);
      }

      Path traceFile =
          LogLinesIoServiceFileBasedImpl.bucketDir(tempDir.toString(), "leaky", BUCKET_MILLIS)
              .resolve("leaky");
      assertEquals(List.of(StorageSize.sizeBytes(traceFile)), reportedBytes);

      List<String> messages = new ArrayList<>();
      io.pump("leaky", BUCKET_MILLIS, dto -> messages.add(dto.getMessage()));
      assertEquals(List.of("buffered-1", "buffered-2"), messages);
    } finally {
      io.deleteAll();
    }
  }

  /** Names as many traces as requested which the service keeps in the shard of the given one. */
  private static List<String> otherTracesInTheShardOf(String traceId, int count) {
    int shardsCount = 2;
    int shard = TraceIdShards.shardFor(traceId, shardsCount);
    List<String> ret = new ArrayList<>();
    for (int candidate = 0; ret.size() < count; candidate++) {
      String otherTrace = "other-" + candidate;
      if (TraceIdShards.shardFor(otherTrace, shardsCount) == shard) {
        ret.add(otherTrace);
      }
    }
    return ret;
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
