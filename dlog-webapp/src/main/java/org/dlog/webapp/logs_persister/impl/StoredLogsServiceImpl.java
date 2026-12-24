package org.dlog.webapp.logs_persister.impl;

import java.util.Collection;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.StoredLogsService;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.springframework.transaction.annotation.Transactional;

public class StoredLogsServiceImpl implements StoredLogsService {
  private final SpanRowService spanRowService;
  private final ExceptionInstanceRowService exceptionInstanceRowService;
  private final ExceptionHashRowService exceptionHashRowService;
  private final LogLinesIoService logLinesIoService;
  private final StoredLogsSizeCache sizeCache;

  public StoredLogsServiceImpl(
      SpanRowService spanRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      ExceptionHashRowService exceptionHashRowService,
      LogLinesIoService logLinesIoService,
      StoredLogsSizeCache sizeCache) {
    this.spanRowService = spanRowService;
    this.exceptionInstanceRowService = exceptionInstanceRowService;
    this.exceptionHashRowService = exceptionHashRowService;
    this.logLinesIoService = logLinesIoService;
    this.sizeCache = sizeCache;
  }

  @Override
  @Transactional
  public void deleteIndexRows(Collection<String> traceIds) {
    if (traceIds.isEmpty()) {
      return;
    }
    exceptionInstanceRowService.deleteByQuery(
        exceptionInstanceRowService.query().in(ExceptionInstanceRow::getTraceId, traceIds));
    spanRowService.deleteByQuery(spanRowService.query().in(SpanRow::getTraceId, traceIds));
  }

  @Override
  @Transactional
  public void deleteAll() {
    // EasyCrud has no method for deleting the whole table, so these queries match every row
    exceptionInstanceRowService.deleteByQuery(
        exceptionInstanceRowService.query().ne(ExceptionInstanceRow::getId, -1L));
    spanRowService.deleteByQuery(spanRowService.query().ne(SpanRow::getTraceId, "asd"));
    exceptionHashRowService.deleteByQuery(
        exceptionHashRowService.query().ne(ExceptionHashRow::getId, -1L));
    logLinesIoService.deleteAll();
    sizeCache.reset();
  }
}
