package org.dlog.webapp.logs_persister.impl;

import com.google.common.base.Preconditions;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.RemovalCause;
import com.google.common.cache.RemovalNotification;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.io.FileUtils;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.PersistedBytesCounter;
import org.dlog.webapp.utils.IdleTrigger;
import org.dlog.webapp.utils.KeyedDebouncingCaller;
import org.dlog.webapp.utils.StorageSize;
import org.dlog.webapp.utils.TraceIdShards;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.summerb.utils.exceptions.ExceptionUtils;

/**
 * File-based implementation persisting one gzip-compressed JSONL file per trace.
 *
 * <p>State is sharded by trace id: streams of one trace are always opened and closed by the same
 * shard, while different shards work with independent caches and locks. This allows concurrent
 * writers for different traces, and {@link #persistLogEvents(Collection, long)} additionally amortizes
 * one lock acquisition over all same-shard events of a batch. The persisted line format is
 * unchanged.
 */
public class LogLinesIoServiceFileBasedImpl implements LogLinesIoService {
  /** Default number of trace-id shards used when none is configured explicitly. */
  public static final int DEFAULT_SHARDS = LogsPersistServiceImpl.DEFAULT_SHARDS;

  private final Logger log = LoggerFactory.getLogger(getClass());

  private final String basePath;
  private final int shardsCount;
  private final Duration deferredCloseMaxAge;
  private final Duration deferredClosePollingPeriod;
  private final PersistedBytesCounter persistedBytesCounter;
  private final Gson gson = new GsonBuilder().create();
  private final Shard[] shards;

  public LogLinesIoServiceFileBasedImpl(String basePath) {
    this(basePath, DEFAULT_SHARDS);
  }

  public LogLinesIoServiceFileBasedImpl(String basePath, int shardsCount) {
    this(
        basePath,
        shardsCount,
        LogsPersistServiceImpl.MAX_AGE,
        LogsPersistServiceImpl.MAINTENANCE_INTERVAL,
        PersistedBytesCounter.NO_OP);
  }

  /**
   * @param deferredCloseMaxAge how long an open trace stream may stay unflushed before the
   *     deferred-close maintenance closes it and makes the persisted lines readable
   * @param deferredClosePollingPeriod how often the deferred-close checker thread wakes up
   */
  public LogLinesIoServiceFileBasedImpl(
      String basePath,
      int shardsCount,
      Duration deferredCloseMaxAge,
      Duration deferredClosePollingPeriod) {
    this(
        basePath,
        shardsCount,
        deferredCloseMaxAge,
        deferredClosePollingPeriod,
        PersistedBytesCounter.NO_OP);
  }

  /**
   * @param deferredCloseMaxAge how long an open trace stream may stay unflushed before the
   *     deferred-close maintenance closes it and makes the persisted lines readable
   * @param deferredClosePollingPeriod how often the deferred-close checker thread wakes up
   * @param persistedBytesCounter receives the allocated size of each closed file; it must be cheap
   *     and non-blocking because it is invoked while holding the shard synchronization root
   */
  public LogLinesIoServiceFileBasedImpl(
      String basePath,
      int shardsCount,
      Duration deferredCloseMaxAge,
      Duration deferredClosePollingPeriod,
      PersistedBytesCounter persistedBytesCounter) {
    Preconditions.checkArgument(shardsCount >= 1, "shardsCount must be >= 1");
    Preconditions.checkNotNull(deferredCloseMaxAge, "deferredCloseMaxAge required");
    Preconditions.checkNotNull(deferredClosePollingPeriod, "deferredClosePollingPeriod required");
    Preconditions.checkNotNull(persistedBytesCounter, "persistedBytesCounter required");
    this.basePath = basePath;
    this.shardsCount = shardsCount;
    this.deferredCloseMaxAge = deferredCloseMaxAge;
    this.deferredClosePollingPeriod = deferredClosePollingPeriod;
    this.persistedBytesCounter = persistedBytesCounter;
    ensureParentDirReady(basePath);

    this.shards = new Shard[shardsCount];
    for (int i = 0; i < shardsCount; i++) {
      this.shards[i] = new Shard();
    }
  }

  private static void ensureParentDirReady(String basePath) {
    try {
      Path filePath = Paths.get(basePath);
      try {
        Files.createDirectories(filePath);
      } catch (IOException e) {
        throw new RuntimeException("Failed to create directories", e);
      }

      File testFile = new File(basePath, "test" + System.currentTimeMillis());
      try {
        FileUtils.write(testFile, "test", StandardCharsets.UTF_8);
        Preconditions.checkState(
            testFile.delete(), "Failed to delete file: %s", testFile.getAbsolutePath());
      } catch (Exception e) {
        throw new RuntimeException(
            "Failed to test create/delete file: " + testFile.getAbsolutePath(), e);
      }
    } catch (Throwable t) {
      throw new RuntimeException("Failed to ensure base path for logs: " + basePath, t);
    }
  }

  @Override
  public void persistLogEvent(LogEventData dto, long bucketMillis) {
    shards[TraceIdShards.shardFor(dto.getTraceId(), shardsCount)].persist(
        List.of(dto), bucketMillis);
  }

  @Override
  public void persistLogEvents(Collection<LogEventData> events, long bucketMillis) {
    if (events == null || events.isEmpty()) {
      return;
    }

    // Group events by shard so each shard's lock is acquired at most once per batch. Events of one
    // shard keep their relative order, which preserves per-trace line ordering within the batch.
    Map<Integer, List<LogEventData>> eventsByShard = new HashMap<>();
    for (LogEventData event : events) {
      eventsByShard
          .computeIfAbsent(
              TraceIdShards.shardFor(event.getTraceId(), shardsCount), k -> new ArrayList<>())
          .add(event);
    }
    for (Map.Entry<Integer, List<LogEventData>> shardBatch : eventsByShard.entrySet()) {
      shards[shardBatch.getKey()].persist(shardBatch.getValue(), bucketMillis);
    }
  }

  public static Path bucketDir(String basePath, String traceId, long bucketMillis) {
    String date =
        LocalDate.ofInstant(Instant.ofEpochMilli(bucketMillis), ZoneOffset.UTC).toString();
    String normalizedTraceId = traceId == null || traceId.isBlank() ? "_" : traceId;
    String prefix = normalizedTraceId.substring(0, Math.min(2, normalizedTraceId.length()));
    return Path.of(basePath, date, prefix);
  }

  private Path determinePathForTraceIdForWriting(String traceId, long bucketMillis) {
    int i = 0;
    Path filePath;
    while ((filePath = determinePathForTraceId(traceId, i, bucketMillis)).toFile().exists()) {
      i++;
    }
    return filePath;
  }

  private Path determinePathForTraceId(String traceId, int shardIdx, long bucketMillis) {
    String fileName = traceId == null || traceId.isBlank() ? "_" : traceId;
    if (shardIdx > 0) {
      fileName += "_" + shardIdx;
    }
    return bucketDir(basePath, traceId, bucketMillis).resolve(fileName);
  }

  @Override
  public long delete(String traceId, long bucketMillis) {
    long deletedSize = 0;
    try {
      int i = 0;
      while (true) {
        Path filePath = determinePathForTraceId(traceId, i, bucketMillis);
        try {
          long fileSize = StorageSize.allocatedBytes(filePath);
          Files.delete(filePath);
          // Count the file only after it was actually deleted
          deletedSize += fileSize;
        } catch (NoSuchFileException ignored) {
          // no file at this index - no more files of this trace
          break;
        }
        i++;
      }
    } catch (IOException e) {
      throw new RuntimeException("Failed to delete log for traceId " + traceId, e);
    }
    return deletedSize;
  }

  @Override
  public void pump(String traceId, long bucketMillis, Function<LogEventData, Boolean> consumer) {
    pumpJson(
        traceId,
        bucketMillis,
        line -> {
          LogEventData dto;
          try {
            dto = gson.fromJson(line, LogEventData.class);
          } catch (Exception e) {
            log.debug(
                "Failed to deserialize line\n{}\nError messages: {}",
                line,
                ExceptionUtils.getAllMessagesRaw(e));
            return false;
          }
          return consumer.apply(dto);
        });
  }

  @Override
  public void pumpJson(String traceId, long bucketMillis, Function<String, Boolean> consumer) {
    int i = 0;
    Path filePath;
    while ((filePath = determinePathForTraceId(traceId, i, bucketMillis)).toFile().exists()) {
      pumpLinesFromFile(consumer, filePath);
      i++;
    }
  }

  @Override
  public void deleteAll() {
    try {
      FileUtils.cleanDirectory(new File(basePath));
    } catch (IOException e) {
      log.warn("deleteAll failed within {}", basePath, e);
    }
  }

  private void pumpLinesFromFile(Function<String, Boolean> consumer, Path path) {
    try (InputStream is =
        new GZIPInputStream(Files.newInputStream(path, StandardOpenOption.READ), 4096)) {
      InputStreamReader inputStreamReader = new InputStreamReader(is, StandardCharsets.UTF_8);
      BufferedReader bufferedReader = new BufferedReader(inputStreamReader);
      String line;
      while ((line = bufferedReader.readLine()) != null) {
        try {
          if (!consumer.apply(line)) {
            // consumer decided to terminate traversing
            return;
          }
        } catch (Exception e) {
          log.warn("Consumer threw exception", e);
          return;
        }
      }
    } catch (EOFException eof) {
      // totally normal if file is still being written
    } catch (Exception e) {
      log.debug("Exception during reading log contents", e);
    }
  }

  /**
   * Per-shard stream state.
   *
   * <p>Each shard owns the synchronization root, the open-stream cache, and the deferred-close
   * machinery previously shared by all events, so writes of different traces can proceed in
   * parallel.
   */
  private record TraceFileKey(String traceId, long bucketMillis) {}

  private record TraceStream(OutputStream out, Path path) {}

  private final class Shard {
    private final Object syncRoot = new Object();

    /**
     * Such cache is needed to optimize performance. We close streams using {@link #postponedClose}.
     * A stream that leaves the cache without the deferred close having run (KeyedDebouncingCaller
     * dropped the pending item under cap pressure) is closed by the cache's removal listener
     * instead - see {@link Shard#Shard()}
     */
    private final Cache<TraceFileKey, TraceStream> outCache;

    private final KeyedDebouncingCaller<TraceFileKey, TraceStream> postponedClose =
        new KeyedDebouncingCaller<>(
            this::closeStream, deferredCloseMaxAge, deferredClosePollingPeriod);

    /** We do not need syncRoot here because writes are supposed to be called single-threaded */
    private final IdleTrigger postponedCloseTrigger =
        new IdleTrigger(
            postponedClose::processExpired,
            syncRoot,
            deferredCloseMaxAge,
            deferredClosePollingPeriod);

    private Shard() {
      // TBD: Consider pulling out "3 seconds" to settings.
      outCache =
          CacheBuilder.newBuilder()
              .expireAfterAccess(Duration.ofSeconds(3))
              // Safety net against file handle leaks: normally the stream is closed by
              // postponedClose (at most deferredCloseMaxAge after the last write), which also
              // removes the entry from the cache. EXPIRED means the entry left the cache without
              // the deferred close having run - only possible when KeyedDebouncingCaller dropped
              // the pending item under pending-items cap pressure - so the stream must be closed
              // here. The cache is only accessed under syncRoot, so the stream is never closed
              // while it is still being written to.
              .removalListener(
                  (RemovalNotification<TraceFileKey, TraceStream> notification) -> {
                    if (notification.getCause() == RemovalCause.EXPIRED
                        && notification.getValue() != null) {
                      releaseStream(notification.getValue());
                    }
                  })
              .build();
    }

    /**
     * Persists a batch of events to their trace files under a single lock acquisition.
     *
     * <p>All events of the batch are serialized before any maintenance runs, so a batch of N events
     * costs one lock round-trip and one maintenance check instead of N.
     *
     * @param events events of traces mapped to this shard, in submission order
     */
    private void persist(List<LogEventData> events, long bucketMillis) {
      try {
        synchronized (syncRoot) {
          for (LogEventData dto : events) {
            OutputStream out = getOutputStream(dto.getTraceId(), bucketMillis);

            out.write(gson.toJson(dto).getBytes(StandardCharsets.UTF_8));
            out.write('\n');
            // NOTE: Do not flush! Otherwise, compressed stream will be corrupted
          }

          postponedClose.processIfDue();
          postponedCloseTrigger.postpone();
        }
      } catch (Exception e) {
        throw new RuntimeException("Failed to persist log line", e);
      }
    }

    /**
     * @return OutputStream where to write log content. IMPORTANT: No need to close it! For
     *     performance reasons we handle closing such streams separately
     */
    private OutputStream getOutputStream(String traceId, long bucketMillis) {
      TraceStream ret;
      TraceFileKey key = new TraceFileKey(traceId, bucketMillis);
      try {
        ret = outCache.getIfPresent(key);
        if (ret == null) {
          Path filePath = determinePathForTraceIdForWriting(traceId, bucketMillis);
          Files.createDirectories(filePath.getParent());
          OutputStream out =
              Files.newOutputStream(
                  filePath,
                  StandardOpenOption.CREATE,
                  StandardOpenOption.WRITE,
                  StandardOpenOption.APPEND);

          ret = new TraceStream(new GZIPOutputStream(out, 4096), filePath);

          outCache.put(key, ret);
        }
        postponedClose.postpone(key, ret);
      } catch (IOException e) {
        throw new RuntimeException("Failed to obtain OutputStream for traceId " + traceId, e);
      }

      return ret.out();
    }

    private void closeStream(TraceFileKey key, TraceStream stream) {
      outCache.invalidate(key);
      releaseStream(stream);
    }

    /** Flushes and closes the stream, then reports its allocated file size. */
    private void releaseStream(TraceStream stream) {
      try {
        stream.out().flush();
        stream.out().close();
      } catch (IOException e) {
        return;
      }
      try {
        persistedBytesCounter.addPersistedBytes(StorageSize.allocatedBytes(stream.path()));
      } catch (RuntimeException e) {
        log.warn("Failed to report the size of closed log file {}", stream.path(), e);
      }
    }
  }
}
