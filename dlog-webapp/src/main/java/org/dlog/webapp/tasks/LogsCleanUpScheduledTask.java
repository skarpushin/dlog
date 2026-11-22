package org.dlog.webapp.tasks;

import com.google.common.base.Preconditions;
import java.io.File;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.apache.commons.io.FileUtils;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.util.StringUtils;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.easycrud.query.Query;
import org.summerb.easycrud.row.HasId;
import org.summerb.utils.easycrud.api.dto.PagerParams;
import org.summerb.utils.easycrud.api.dto.PaginatedList;

public class LogsCleanUpScheduledTask {
  private final Logger log = LoggerFactory.getLogger(getClass());

  private final SpanRowService spanRowService;
  private final ExceptionInstanceRowService exceptionInstanceRowService;
  private final LogLinesIoService logLinesIoService;
  private final Duration maxAge;
  private final long maxSizeBytes;
  private final File directory;

  public LogsCleanUpScheduledTask(
      SpanRowService spanRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      LogLinesIoService logLinesIoService,
      Duration maxAge,
      long maxSizeBytes,
      String basePath) {
    Preconditions.checkNotNull(spanRowService, "spanRowService required");
    Preconditions.checkNotNull(exceptionInstanceRowService, "exceptionInstanceRowService required");
    Preconditions.checkNotNull(logLinesIoService, "logLinesIoService required");
    Preconditions.checkNotNull(maxAge, "maxAge required");
    Preconditions.checkArgument(
        maxAge.compareTo(Duration.ofDays(1)) >= 1, "Duration supposed to be at least 1 day");
    Preconditions.checkArgument(maxSizeBytes > 0, "maxSizeBytes required");
    Preconditions.checkArgument(StringUtils.hasText(basePath), "basePath required");

    this.exceptionInstanceRowService = exceptionInstanceRowService;
    this.spanRowService = spanRowService;
    this.logLinesIoService = logLinesIoService;
    this.maxAge = maxAge;
    this.maxSizeBytes = maxSizeBytes;
    this.directory = new File(basePath);
  }

  @Scheduled(fixedRate = 10, timeUnit = TimeUnit.MINUTES, initialDelay = 0)
  public void cleanup() {
    try {
      eliminateExcessiveSpaceConsumption();
      deleteOldLogs();
    } catch (Exception e) {
      log.warn("cleanup failed", e);
    }
  }

  private void eliminateExcessiveSpaceConsumption() {
    long occupiedSpace = FileUtils.sizeOfDirectory(directory);
    if (occupiedSpace > maxSizeBytes) {
      log.debug(
          "Occupied space {} larger than cleanup threshold {}. Performing cleanup",
          FileUtils.byteCountToDisplaySize(occupiedSpace),
          FileUtils.byteCountToDisplaySize(maxSizeBytes));
    }
    int deletedSpansCount = 0;

    while (occupiedSpace > maxSizeBytes) {
      // Find oldest trace
      SpanRow spanTrace =
          spanRowService
              .query()
              .eq(SpanRow::getParentSpanId, "")
              .findFirst(OrderBy.Asc(SpanRow.FN_FINISHED_AT));
      if (spanTrace == null) {
        break;
      }

      deletedSpansCount++;

      deleteAllSpansForTraceId(spanTrace.getTraceId());
      logLinesIoService.delete(spanTrace.getTraceId());

      occupiedSpace = FileUtils.sizeOfDirectory(directory);
    }

    if (deletedSpansCount > 0) {
      log.debug("Deleted {} traces to free up space", deletedSpansCount);
    }
  }

  private void deleteAllSpansForTraceId(String traceId) {
    log.info("Deleting all spans for traceId {}..", traceId);
    int deletedSpanRows =
        spanRowService.deleteByQuery(spanRowService.query().eq(SpanRow::getTraceId, traceId));
    int deletedExceptionHashes =
        exceptionInstanceRowService.deleteByQuery(
            exceptionInstanceRowService.query().eq(ExceptionInstanceRow::getTraceId, traceId));
    log.info(
        "..deleted count spans={}, exceptionInstances={}", deletedSpanRows, deletedExceptionHashes);
  }

  private void deleteOldLogs() {
    var q =
        spanRowService
            .query()
            .le(SpanRow::getFinishedAt, System.currentTimeMillis() - maxAge.toMillis())
            .eq(SpanRow::getParentSpanId, "");

    paginateThrough(
        q,
        10,
        OrderBy.Asc(SpanRow.FN_FINISHED_AT),
        span -> {
          log.info("Cleaning up traceId {}", span.getTraceId());
          deleteAllSpansForTraceId(span.getTraceId());
          logLinesIoService.delete(span.getTraceId());
        });
  }

  // TBD: Move to summerb exports => and then to service and query themselves
  public static <TId, TRow extends HasId<TId>> void paginateThrough(
      Query<TId, TRow> query, int pageSize, OrderBy orderBy, Consumer<TRow> rowCallback) {

    PagerParams pager = new PagerParams(0, pageSize);
    PaginatedList<TRow> results = query.find(pager, orderBy);
    while (results.getHasItems()) {
      results.getItems().forEach(rowCallback);

      pager =
          new PagerParams(
              results.getPagerParams().getOffset() + results.getItems().size(), pageSize);
      results = query.find(pager, orderBy);
    }
  }
}
