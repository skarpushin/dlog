package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.common.cache.Cache;
import java.lang.reflect.Field;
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
 * stream go idle past {@code expireAfterAccess}, and forcing cache maintenance: the removal
 * listener must close the stream and make the buffered lines readable.
 */
class LogLinesIoServiceFileBasedImplEvictedStreamTest {

  /** Longer than the test duration, so the deferred close never fires during the test */
  private static final Duration DEFERRED_CLOSE_MAX_AGE = Duration.ofSeconds(60);

  private static final Duration DEFERRED_CLOSE_POLLING = Duration.ofMillis(200);

  /** Hardcoded as {@code expireAfterAccess} in the Shard constructor; must idle longer */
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

      Cache<?, ?> outCache = outCacheOf(io, "leaky");
      Thread.sleep(CACHE_TTL_MILLIS + 500); // let the entry go idle past expireAfterAccess

      // No cache op happened while the entry idled, so Guava's maintenance (and thus the removal
      // listener) has not run yet: force it.
      outCache.cleanUp();

      Path traceFile =
          LogLinesIoServiceFileBasedImpl.bucketDir(tempDir.toString(), "leaky", BUCKET_MILLIS)
              .resolve("leaky");
      assertEquals(List.of(StorageSize.allocatedBytes(traceFile)), reportedBytes);

      List<String> messages = new ArrayList<>();
      io.pump("leaky", BUCKET_MILLIS, dto -> messages.add(dto.getMessage()));
      assertEquals(List.of("buffered-1", "buffered-2"), messages);
    } finally {
      io.deleteAll();
    }
  }

  private static Cache<?, ?> outCacheOf(LogLinesIoServiceFileBasedImpl io, String traceId)
      throws Exception {
    Object[] shards = (Object[]) field(io, "shards");
    Object shard = shards[TraceIdShards.shardFor(traceId, shards.length)];
    return (Cache<?, ?>) field(shard, "outCache");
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
