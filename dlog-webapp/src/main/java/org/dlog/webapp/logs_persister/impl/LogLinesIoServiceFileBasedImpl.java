package org.dlog.webapp.logs_persister.impl;

import com.google.common.base.Preconditions;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.RemovalCause;
import com.google.common.cache.RemovalNotification;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.BufferedReader;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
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
import org.dlog.webapp.logs_persister.PersistThreads;
import org.dlog.webapp.logs_persister.PersistedBytesCounter;
import org.dlog.webapp.utils.IdleTrigger;
import org.dlog.webapp.utils.KeyedDebouncingCaller;
import org.dlog.webapp.utils.StorageSize;
import org.dlog.webapp.utils.TraceIdShards;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.summerb.utils.exceptions.ExceptionUtils;

/**
 * File-based implementation which persists one gzip-compressed JSONL file per trace.
 *
 * <p>State is sharded by trace id: streams of one trace are always opened and closed by the same
 * shard, while different shards work with independent caches and locks. This allows concurrent
 * writers for different traces, and {@link #persistLogEvents(Collection, long)} additionally
 * amortizes one lock acquisition over all same-shard events of a batch. The persisted line format
 * is unchanged.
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
   * Creates the service with the given base path and shard count and the default deferred-close
   * settings.
   *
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
   * Creates the service with the given base path, shard count and deferred-close settings.
   *
   * @param deferredCloseMaxAge how long an open trace stream may stay unflushed before the
   *     deferred-close maintenance closes it and makes the persisted lines readable
   * @param deferredClosePollingPeriod how often the deferred-close checker thread wakes up
   * @param persistedBytesCounter receives the size of each closed file; it must be cheap and
   *     non-blocking because it is invoked while holding the shard synchronization root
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
      this.shards[i] = new Shard(i);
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

  /**
   * Deletes every file of the trace. A file which the clean-up task deleted in the meantime ends
   * the deletion, and an attempt to delete a file which cannot be deleted fails this method.
   */
  @Override
  public long delete(String traceId, long bucketMillis) {
    long deletedSize = 0;
    try {
      for (int i = 0; ; i++) {
        long deletedFileBytes = deleteTraceFile(traceId, i, bucketMillis);
        if (deletedFileBytes < 0) {
          return deletedSize;
        }
        deletedSize += deletedFileBytes;
      }
    } catch (IOException e) {
      throw new RuntimeException("Failed to delete log for traceId " + traceId, e);
    }
  }

  /**
   * Deletes the file of the trace with the given index.
   *
   * @return size of the deleted file, or {@code -1} when the trace has no file with this index
   */
  private long deleteTraceFile(String traceId, int fileIndex, long bucketMillis)
      throws IOException {
    Path filePath = determinePathForTraceId(traceId, fileIndex, bucketMillis);
    long fileSize;
    try {
      fileSize = StorageSize.sizeBytes(filePath);
      Files.delete(filePath);
    } catch (NoSuchFileException e) {
      // No file at this index means there are no more files of this trace
      return -1;
    }
    // Count the file only after it was actually deleted
    return fileSize;
  }

  @Override
  public void pump(String traceId, long bucketMillis, Function<LogEventData, Boolean> consumer) {
    pumpJson(traceId, bucketMillis, line -> deserializeAndConsume(line, consumer));
  }

  /**
   * Deserializes the stored line and offers the event to the consumer. A line which cannot be
   * deserialized ends the traversal instead of failing it: the consumer has received every event
   * stored before the line, and an incomplete last line is what a file has while it is still being
   * written to.
   */
  private Boolean deserializeAndConsume(String line, Function<LogEventData, Boolean> consumer) {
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

  /**
   * Offers the stored lines of the file to the consumer one by one. The lines read until an
   * exception are offered even when the rest of the file cannot be read: a file which is still
   * being written to ends without the trailer of the gzip stream.
   */
  private void pumpLinesFromFile(Function<String, Boolean> consumer, Path path) {
    try (InputStream is =
        new GZIPInputStream(Files.newInputStream(path, StandardOpenOption.READ), 4096)) {
      InputStreamReader inputStreamReader = new InputStreamReader(is, StandardCharsets.UTF_8);
      BufferedReader bufferedReader = new BufferedReader(inputStreamReader);
      pumpLines(bufferedReader, consumer);
    } catch (EOFException eof) {
      // Totally normal if the file is still being written to
      log.debug("Log file {} is not complete yet", path);
    } catch (Exception e) {
      log.debug("Exception during reading log contents", e);
    }
  }

  /**
   * Offers the lines of the file to the consumer one by one until the consumer stops the traversal
   * or throws an exception.
   */
  private void pumpLines(BufferedReader bufferedReader, Function<String, Boolean> consumer)
      throws IOException {
    String line;
    while ((line = bufferedReader.readLine()) != null) {
      if (!offerLine(line, consumer)) {
        return;
      }
    }
  }

  /**
   * Offers one line to the consumer.
   *
   * @return {@code true} when the traversal is to continue
   */
  private boolean offerLine(String line, Function<String, Boolean> consumer) {
    try {
      return consumer.apply(line);
    } catch (Exception e) {
      log.warn("Consumer threw exception", e);
      return false;
    }
  }

  /**
   * Holds the trace and the bucket its lines are persisted to. It identifies a stream in the shard
   * cache.
   */
  private record TraceFileKey(String traceId, long bucketMillis) {}

  /** A gzip stream open for writing the lines of one trace, and the file it writes to. */
  private record TraceStream(OutputStream out, Path path) {}

  /**
   * Holds the per-shard stream state.
   *
   * <p>Each shard owns the synchronization root, the open-stream cache, and the deferred-close
   * machinery previously shared by all events, so writes of different traces can proceed in
   * parallel.
   */
  private final class Shard {
    private final Object syncRoot = new Object();

    /**
     * The cache exists to optimize performance; streams are closed by {@link #postponedClose}. A
     * stream that leaves the cache without the deferred close having run (KeyedDebouncingCaller
     * dropped the pending item under cap pressure) is closed by the cache's removal listener
     * instead (see {@link Shard#Shard(int)}).
     */
    private final Cache<TraceFileKey, TraceStream> outCache;

    private final KeyedDebouncingCaller<TraceFileKey, TraceStream> postponedClose =
        new KeyedDebouncingCaller<>(
            this::closeStream, deferredCloseMaxAge, deferredClosePollingPeriod);

    /**
     * This trigger needs no {@code syncRoot} because writes are supposed to be called
     * single-threaded.
     */
    private final IdleTrigger postponedCloseTrigger;

    private Shard(int index) {
      postponedCloseTrigger =
          new IdleTrigger(
              PersistThreads.NAME_PREFIX + "shard-" + index + "-file",
              postponedClose::flushExpired,
              syncRoot,
              deferredCloseMaxAge,
              deferredClosePollingPeriod);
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
     * @throws RuntimeException when an event cannot be written or the deferred close of the streams
     *     cannot be attended to
     */
    private void persist(List<LogEventData> events, long bucketMillis) {
      try {
        synchronized (syncRoot) {
          writeEvents(events, bucketMillis);
          postponedClose.flushIfDue();
          postponedCloseTrigger.postpone();
        }
      } catch (Exception e) {
        throw new RuntimeException("Failed to persist log line", e);
      }
    }

    /** Appends every event of the batch to the stream of its trace file. */
    private void writeEvents(List<LogEventData> events, long bucketMillis) throws IOException {
      for (LogEventData dto : events) {
        OutputStream out = getOutputStream(dto.getTraceId(), bucketMillis);

        out.write(gson.toJson(dto).getBytes(StandardCharsets.UTF_8));
        out.write('\n');
        // NOTE: Do not flush! Otherwise, compressed stream will be corrupted
      }
    }

    /**
     * Returns the stream to write the log content to. The caller must not close the stream; the
     * deferred-close maintenance closes it separately for performance reasons.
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

    /**
     * Flushes and closes the stream, then reports its file size. A failure to flush or to close the
     * stream is logged, and the size of its file is not reported.
     */
    private void releaseStream(TraceStream stream) {
      try {
        stream.out().flush();
        stream.out().close();
      } catch (IOException e) {
        log.warn("Failed to close log file {}", stream.path(), e);
        return;
      }
      try {
        persistedBytesCounter.addPersistedBytes(StorageSize.sizeBytes(stream.path()));
      } catch (RuntimeException e) {
        log.warn("Failed to report the size of closed log file {}", stream.path(), e);
      }
    }
  }
}
