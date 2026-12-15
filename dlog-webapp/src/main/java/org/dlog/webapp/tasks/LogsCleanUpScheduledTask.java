package org.dlog.webapp.tasks;

import com.google.common.base.Preconditions;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.io.FileUtils;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.dlog.webapp.utils.StorageSize;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.util.StringUtils;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.easycrud.query.Query;
import org.summerb.utils.easycrud.api.dto.Top;

/**
 * Keeps stored logs within the configured size and age limits. Ingestion is much faster than any
 * per-trace clean-up can ever be, so this task is built for throughput: it starts from the {@link
 * StoredLogsSizeCache} snapshot instead of re-scanning the whole directory on every run, deletes
 * traces in large batched pages (one {@code DELETE} query per table per page) and runs on a short
 * configurable delay rather than rarely and long. Bytes freed by the deletions are reported back to
 * the shared snapshot, so the next run (which starts from the same snapshot) does not delete the
 * same over-the-limit amount again. A failure to delete files of a single trace is isolated to that
 * trace; leftover files of traces that are already gone from the database are eventually removed by
 * {@link #deleteOrphanedFiles(CleanupStats)}.
 */
public class LogsCleanUpScheduledTask {
  private final Logger log = LoggerFactory.getLogger(getClass());

  /** Number of oldest traces deleted per page of the size pass */
  static final int SIZE_PASS_PAGE_SIZE = 500;

  /** Number of oldest traces deleted per page of the age pass */
  static final int AGE_PASS_PAGE_SIZE = 500;

  /** Upper bound of orphaned files processed per run to keep a single run finite */
  static final int ORPHAN_SWEEP_MAX_FILES = 10_000;

  /** Suffix of non-first shard files of a trace, see LogLinesIoServiceFileBasedImpl */
  private static final Pattern SHARD_FILE_SUFFIX = Pattern.compile("(.+)_\\d+");

  private final SpanRowService spanRowService;
  private final ExceptionInstanceRowService exceptionInstanceRowService;
  private final LogLinesIoService logLinesIoService;
  private final StoredLogsSizeCache sizeCache;
  private final Duration maxAge;
  private final long maxSizeBytes;
  private final Path directory;

  public LogsCleanUpScheduledTask(
      SpanRowService spanRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      LogLinesIoService logLinesIoService,
      StoredLogsSizeCache sizeCache,
      Duration maxAge,
      long maxSizeBytes,
      String basePath) {
    Preconditions.checkNotNull(spanRowService, "spanRowService required");
    Preconditions.checkNotNull(exceptionInstanceRowService, "exceptionInstanceRowService required");
    Preconditions.checkNotNull(logLinesIoService, "logLinesIoService required");
    Preconditions.checkNotNull(sizeCache, "sizeCache required");
    Preconditions.checkNotNull(maxAge, "maxAge required");
    Preconditions.checkArgument(
        maxAge.compareTo(Duration.ofDays(1)) >= 1, "Duration supposed to be at least 1 day");
    Preconditions.checkArgument(maxSizeBytes > 0, "maxSizeBytes required");
    Preconditions.checkArgument(StringUtils.hasText(basePath), "basePath required");

    this.exceptionInstanceRowService = exceptionInstanceRowService;
    this.spanRowService = spanRowService;
    this.logLinesIoService = logLinesIoService;
    this.sizeCache = sizeCache;
    this.maxAge = maxAge;
    this.maxSizeBytes = maxSizeBytes;
    this.directory = Path.of(basePath);
  }

  /**
   * A short {@code fixedDelay} (rather than a rarely firing {@code fixedRate}) bounds how far the
   * backlog can grow between runs and never queues overlapping runs.
   */
  @Scheduled(
      fixedDelayString = "${maintenance.cleanup.interval-seconds:60}",
      initialDelay = 0,
      timeUnit = TimeUnit.SECONDS)
  public void cleanup() {
    long startNanos = System.nanoTime();
    CleanupStats stats = new CleanupStats();
    try {
      eliminateExcessiveSpaceConsumption(stats);
      deleteOldLogs(stats);
    } catch (Exception e) {
      log.warn("cleanup failed", e);
    }
    if (stats.deletedTraces > 0) {
      long tookMillis = Math.max(1, (System.nanoTime() - startNanos) / 1_000_000);
      log.info(
          "Cleanup deleted {} traces, freed up {}, took {} ms ({}/sec traces, {}/sec bytes)",
          stats.deletedTraces,
          FileUtils.byteCountToDisplaySize(stats.freedSpaceBytes),
          tookMillis,
          perSecond(stats.deletedTraces, tookMillis),
          perSecond(stats.freedSpaceBytes, tookMillis));
    }
  }

  private static long perSecond(long value, long tookMillis) {
    return value * 1000 / tookMillis;
  }

  private void eliminateExcessiveSpaceConsumption(CleanupStats stats) {
    // Start from the cached size snapshot instead of walking the whole directory on every run.
    // Bytes of every deleted trace are subtracted locally (no additional scans within the run)
    // and reported back to the cache, so the next run starts from the updated size rather than
    // from the same stale pre-deletion value.
    long occupiedSpace = sizeCache.get().getSizeBytes();
    while (occupiedSpace > maxSizeBytes) {
      // Find the oldest page of traces and delete their rows with one query per table
      List<SpanRow> page =
          spanRowService
              .query()
              .isNull(SpanRow::getParentSpanId)
              .findPage(new Top(SIZE_PASS_PAGE_SIZE), OrderBy.Asc(SpanRow.FN_FINISHED_AT));
      if (page.isEmpty()) {
        // No traces left in the database, yet the folder is still over the limit: the remaining
        // space is occupied by orphaned files of traces that are already gone from the database
        deleteOrphanedFiles(stats);
        return;
      }

      List<SpanRow> traces = uniqueTraceRows(page);
      List<String> traceIds = traces.stream().map(SpanRow::getTraceId).toList();
      deleteAllSpansForTraceIds(traceIds);
      for (SpanRow row : traces) {
        occupiedSpace -= deleteTraceFilesSafely(row, stats);
      }
    }
  }

  /** Deletes DB rows of all given trace ids with a single query per table. */
  private void deleteAllSpansForTraceIds(Collection<String> traceIds) {
    if (traceIds.isEmpty()) {
      return;
    }
    exceptionInstanceRowService.deleteByQuery(
        exceptionInstanceRowService.query().in(ExceptionInstanceRow::getTraceId, traceIds));
    spanRowService.deleteByQuery(spanRowService.query().in(SpanRow::getTraceId, traceIds));
  }

  private void deleteOldLogs(CleanupStats stats) {
    Query<String, SpanRow> q =
        spanRowService
            .query()
            .le(SpanRow::getFinishedAt, System.currentTimeMillis() - maxAge.toMillis())
            .isNull(SpanRow::getParentSpanId);

    List<SpanRow> page;
    while (!(page = q.findPage(new Top(AGE_PASS_PAGE_SIZE), OrderBy.Asc(SpanRow.FN_FINISHED_AT)))
        .isEmpty()) {
      // Rows are deleted from DB in batches: one query per table for the whole page
      List<SpanRow> traces = uniqueTraceRows(page);
      List<String> traceIds = traces.stream().map(SpanRow::getTraceId).toList();
      deleteAllSpansForTraceIds(traceIds);
      for (SpanRow row : traces) {
        deleteTraceFilesSafely(row, stats);
      }
    }
  }

  /**
   * Deletes log files of a single trace, isolating the failure to that trace: by this moment its
   * rows are already deleted from the database, so letting the exception escape would abort the
   * whole run and leave this trace's files orphaned forever. Such files are removed later by {@link
   * #deleteOrphanedFiles(CleanupStats)}.
   *
   * @return bytes freed up on disk, zero if nothing (or not everything) could be deleted
   */
  private long deleteTraceFilesSafely(SpanRow row, CleanupStats stats) {
    String traceId = row.getTraceId();
    try {
      long freedBytes = logLinesIoService.delete(traceId, row.getBucket());
      stats.traceDeleted(freedBytes);
      // Otherwise the next run would see the same stale pre-deletion size and delete the same
      // over-the-limit amount again
      sizeCache.subtractFreedBytes(freedBytes);
      return freedBytes;
    } catch (Exception e) {
      log.warn("Failed to delete log files of trace {}", traceId, e);
      stats.traceDeleted(0);
      return 0;
    }
  }

  /**
   * Sweeps files of traces that do not exist in the database anymore ("orphans"). Orphans appear
   * when log files of already deleted traces could not be removed - without this sweep the size cap
   * could stay permanently unenforceable because the database has nothing left to delete.
   *
   * <p>Only files not modified within {@code maxAge} are considered: a file of a live trace is
   * always fresher than that, while rows of an aged trace get deleted within seconds by the passes
   * above. A file is deleted only after the database confirmed none of its possible trace ids
   * (files are named "{traceId}" or "{traceId}_{n}") exists anymore. The number of files processed
   * per run is bounded to keep a single run finite. Direct files under the storage root are also
   * checked for leftovers from the legacy flat layout.
   */
  private void deleteOrphanedFiles(CleanupStats stats) {
    if (!Files.isDirectory(directory)) {
      return;
    }
    long orphanedBefore = System.currentTimeMillis() - maxAge.toMillis();
    log.info(
        "Storage is over the limit while there are no traces left in the database - sweeping "
            + "log files not modified within {} as orphans",
        maxAge);
    int swept = 0;
    try (DirectoryStream<Path> topLevelEntries = Files.newDirectoryStream(directory)) {
      for (Path dateDir : topLevelEntries) {
        if (Files.isRegularFile(dateDir)) {
          if (swept >= ORPHAN_SWEEP_MAX_FILES) {
            log.info("Orphaned files sweep stopped early: {} files processed in this run", swept);
            return;
          }
          if (sweepFileIfOrphaned(dateDir, orphanedBefore, stats)) {
            swept++;
          }
          continue;
        }
        if (!Files.isDirectory(dateDir)) {
          continue;
        }
        try (DirectoryStream<Path> prefixDirs = Files.newDirectoryStream(dateDir)) {
          for (Path prefixDir : prefixDirs) {
            if (!Files.isDirectory(prefixDir)) {
              continue;
            }
            try (DirectoryStream<Path> files = Files.newDirectoryStream(prefixDir)) {
              for (Path file : files) {
                if (swept >= ORPHAN_SWEEP_MAX_FILES) {
                  log.info(
                      "Orphaned files sweep stopped early: {} files processed in this run", swept);
                  return;
                }
                if (sweepFileIfOrphaned(file, orphanedBefore, stats)) {
                  swept++;
                }
              }
            }
            deleteIfEmpty(prefixDir);
          }
        }
        deleteIfEmpty(dateDir);
      }
    } catch (IOException e) {
      log.warn("Failed to sweep orphaned log files in {}", directory, e);
    }
  }

  /**
   * @return true if the file was recognized as an orphaned log file and deleted
   */
  private boolean sweepFileIfOrphaned(Path file, long orphanedBefore, CleanupStats stats) {
    BasicFileAttributes attrs;
    try {
      attrs = Files.readAttributes(file, BasicFileAttributes.class);
    } catch (IOException e) {
      return false; // just vanished or not accessible - not a problem of this run
    }
    if (!attrs.isRegularFile() || attrs.lastModifiedTime().toMillis() >= orphanedBefore) {
      return false;
    }

    String fileName = file.getFileName().toString();
    String traceId = traceIdOf(fileName);
    // A trace id may itself end with "_{digits}", so check both interpretations: if any of them
    // is still known to the database, the file belongs to a live trace and must be kept
    if (traceExists(traceId) || (!traceId.equals(fileName) && traceExists(fileName))) {
      return false;
    }
    deleteFileDirectlySafely(file, stats);
    return true;
  }

  private static void deleteIfEmpty(Path directory) {
    try (DirectoryStream<Path> children = Files.newDirectoryStream(directory)) {
      if (!children.iterator().hasNext()) {
        Files.deleteIfExists(directory);
      }
    } catch (IOException e) {
      // A non-empty directory or one concurrently changed by another cleanup run is harmless.
    }
  }

  private static List<SpanRow> uniqueTraceRows(List<SpanRow> rows) {
    Map<String, SpanRow> rowsByTrace = new LinkedHashMap<>();
    for (SpanRow row : rows) {
      rowsByTrace.putIfAbsent(row.getTraceId(), row);
    }
    return new ArrayList<>(rowsByTrace.values());
  }

  /**
   * Deletes a single file, isolating the failure to that file (see {@link
   * #deleteTraceFilesSafely(String, CleanupStats)})
   */
  private void deleteFileDirectlySafely(Path file, CleanupStats stats) {
    try {
      long freedBytes = StorageSize.allocatedBytes(file);
      Files.delete(file);
      stats.traceDeleted(freedBytes);
      sizeCache.subtractFreedBytes(freedBytes);
    } catch (IOException e) {
      log.warn("Failed to delete orphaned log file {}", file, e);
    }
  }

  /**
   * @return the trace id of a trace file named "{traceId}" or "{traceId}_{n}" where n is the shard
   *     index of the file (see LogLinesIoServiceFileBasedImpl)
   */
  private static String traceIdOf(String fileName) {
    Matcher matcher = SHARD_FILE_SUFFIX.matcher(fileName);
    return matcher.matches() ? matcher.group(1) : fileName;
  }

  /**
   * @return true if the database still contains any row of the given trace id
   */
  private boolean traceExists(String traceId) {
    return spanRowService.query().eq(SpanRow::getTraceId, traceId).findFirst() != null;
  }

  /**
   * Aggregates the outcome of a single cleanup run so that {@link #cleanup()} can emit at most one
   * summary log record covering both phases.
   */
  private static final class CleanupStats {
    private int deletedTraces;
    private long freedSpaceBytes;

    private void traceDeleted(long freedBytes) {
      deletedTraces++;
      freedSpaceBytes += freedBytes;
    }
  }
}
