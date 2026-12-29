package org.dlog.webapp.tasks.impl;

import com.google.common.base.Preconditions;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.apache.commons.io.FileUtils;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.LogSpan;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.FileShard;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.StoredLogsService;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.dlog.webapp.tasks.LogsCleanUpScheduledTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.easycrud.query.Query;
import org.summerb.utils.easycrud.api.dto.Top;

/**
 * Keeps stored logs within the configured limits the way {@link LogsCleanUpScheduledTask}
 * describes. Ingestion is much faster than any clean-up can ever be, so this task is built for
 * throughput: it starts from the {@link StoredLogsSizeCache} snapshot instead of re-scanning the
 * whole folder on every run, deletes whole file shards and the rows of traces in batched pages (one
 * {@code DELETE} query per table per page), and runs on a short configurable delay rather than
 * rarely and long. Bytes freed by the deletions are reported back to the shared snapshot, so the
 * next run (which starts from the same snapshot) does not delete the same over-the-limit amount
 * again.
 */
public class LogsCleanUpScheduledTaskImpl implements LogsCleanUpScheduledTask {
  private final Logger log = LoggerFactory.getLogger(getClass());

  /** Holds the number of oldest traces deleted per page of the age pass. */
  static final int TRACES_PER_PAGE = 500;

  private final SpanRowService spanRowService;
  private final StoredLogsService storedLogsService;
  private final LogLinesIoService logLinesIoService;
  private final StoredLogsSizeCache sizeCache;
  private final Duration maxAge;
  private final long maxSizeBytes;

  public LogsCleanUpScheduledTaskImpl(
      SpanRowService spanRowService,
      StoredLogsService storedLogsService,
      LogLinesIoService logLinesIoService,
      StoredLogsSizeCache sizeCache,
      Duration maxAge,
      long maxSizeBytes) {
    Preconditions.checkNotNull(spanRowService, "spanRowService required");
    Preconditions.checkNotNull(storedLogsService, "storedLogsService required");
    Preconditions.checkNotNull(logLinesIoService, "logLinesIoService required");
    Preconditions.checkNotNull(sizeCache, "sizeCache required");
    Preconditions.checkNotNull(maxAge, "maxAge required");
    Preconditions.checkArgument(
        maxAge.compareTo(Duration.ofDays(1)) >= 1, "Duration supposed to be at least 1 day");
    Preconditions.checkArgument(maxSizeBytes > 0, "maxSizeBytes required");

    this.spanRowService = spanRowService;
    this.storedLogsService = storedLogsService;
    this.logLinesIoService = logLinesIoService;
    this.sizeCache = sizeCache;
    this.maxAge = maxAge;
    this.maxSizeBytes = maxSizeBytes;
  }

  /**
   * A short {@code fixedDelay} (rather than a rarely firing {@code fixedRate}) bounds how far the
   * backlog can grow between runs and never queues overlapping runs.
   */
  @Override
  @Scheduled(
      fixedDelayString = "${maintenance.cleanup.interval-seconds}",
      initialDelay = 0,
      timeUnit = TimeUnit.SECONDS)
  public void cleanup() {
    LogSpan logSpan = DLogContextHolder.getIfPresent();
    if (logSpan != null) {
      logSpan.setAction("Logs clean-up");
    }
    long startNanos = System.nanoTime();
    CleanupStats stats = new CleanupStats();
    try {
      eliminateExcessiveSpaceConsumption(stats);
      deleteOldLogs(stats);
    } catch (Exception e) {
      log.warn("cleanup failed", e);
    }
    if (stats.deletedSomething()) {
      long tookMillis = Math.max(1, (System.nanoTime() - startNanos) / 1_000_000);
      log.info(
          "Cleanup deleted {} traces and {} file shards, freed up {}, took {} ms ({}/sec bytes)",
          stats.deletedTraces,
          stats.deletedFileShards,
          FileUtils.byteCountToDisplaySize(stats.freedSpaceBytes),
          tookMillis,
          perSecond(stats.freedSpaceBytes, tookMillis));
    }
  }

  private static long perSecond(long value, long tookMillis) {
    return value * 1000 / tookMillis;
  }

  /**
   * Deletes the oldest stored log lines until the stored logs are under the limit. The stored logs
   * start from the cached size snapshot instead of walking the whole folder on every run: the bytes
   * of every deleted file are subtracted locally and reported back to the cache, so the next run
   * starts from the updated size rather than from the stale pre-deletion value.
   */
  private void eliminateExcessiveSpaceConsumption(CleanupStats stats) {
    // The shards of one date are listed at a time, oldest date first, so that the walk stops as
    // soon
    // as the size fits however many shards the folder holds
    for (LocalDate date : logLinesIoService.findFileShardDates()) {
      for (FileShard fileShard : logLinesIoService.findFileShards(date)) {
        if (!isOverLimit()) {
          return;
        }
        if (logLinesIoService.isFileShardOpen(fileShard)) {
          continue;
        }
        deleteFileShard(fileShard, true, stats);
      }
    }
  }

  private boolean isOverLimit() {
    return sizeCache.get().getSizeBytes() > maxSizeBytes;
  }

  private void deleteOldLogs(CleanupStats stats) {
    deleteOldTraces(stats);
    deleteOldFileShards(stats);
  }

  /** Deletes the traces whose root span finished more than the maximum age ago, in pages. */
  private void deleteOldTraces(CleanupStats stats) {
    Query<String, SpanRow> q =
        spanRowService
            .query()
            .le(SpanRow::getFinishedAt, System.currentTimeMillis() - maxAge.toMillis())
            .isNull(SpanRow::getParentSpanId);

    while (true) {
      List<SpanRow> page =
          q.findPage(new Top(TRACES_PER_PAGE), OrderBy.Asc(SpanRow.FN_FINISHED_AT));
      if (page.isEmpty()) {
        return;
      }
      Set<String> traceIds = new LinkedHashSet<>();
      for (SpanRow row : page) {
        traceIds.add(row.getTraceId());
      }
      storedLogsService.deleteIndexRows(traceIds);
      stats.tracesDeleted(traceIds.size());
    }
  }

  /** Deletes the file shards of the dates which ended more than the maximum age ago. */
  private void deleteOldFileShards(CleanupStats stats) {
    Instant lastPossibleWrite = Instant.now().minus(maxAge);
    for (LocalDate date : logLinesIoService.findFileShardDates()) {
      // No line was written to a shard of the date after the date ended
      Instant endOfDate = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
      if (endOfDate.isAfter(lastPossibleWrite)) {
        return;
      }
      for (FileShard fileShard : logLinesIoService.findFileShards(date)) {
        deleteFileShard(fileShard, false, stats);
      }
    }
  }

  /**
   * Deletes one file shard: the rows go first, so that a file which cannot be deleted is deleted by
   * the next run without them. The failure is isolated to the shard.
   *
   * @param deleteTracesStoredOnlyInIt tells whether the index rows of the traces whose lines are
   *     stored only in this file shard are deleted too
   */
  private void deleteFileShard(
      FileShard fileShard, boolean deleteTracesStoredOnlyInIt, CleanupStats stats) {
    try {
      if (deleteTracesStoredOnlyInIt) {
        stats.tracesDeleted(
            storedLogsService.deleteIndexRowsOfTracesStoredOnlyInFileShard(fileShard));
      }
      storedLogsService.deleteFileShardIndexRows(fileShard);
      long freedBytes = logLinesIoService.deleteFileShard(fileShard);
      stats.fileShardDeleted(freedBytes);
      // Otherwise the next run would see the same stale pre-deletion size and delete the same
      // over-the-limit amount again
      sizeCache.subtractFreedBytes(freedBytes);
    } catch (Exception e) {
      log.warn("Failed to delete file shard {}", fileShard, e);
    }
  }

  /**
   * Aggregates the outcome of a single cleanup run so that {@link #cleanup()} can emit at most one
   * summary log record covering both phases.
   */
  private static final class CleanupStats {
    private int deletedTraces;
    private int deletedFileShards;
    private long freedSpaceBytes;

    private void tracesDeleted(int count) {
      deletedTraces += count;
    }

    private void fileShardDeleted(long freedBytes) {
      deletedFileShards++;
      freedSpaceBytes += freedBytes;
    }

    private boolean deletedSomething() {
      return deletedTraces > 0 || deletedFileShards > 0;
    }
  }
}
