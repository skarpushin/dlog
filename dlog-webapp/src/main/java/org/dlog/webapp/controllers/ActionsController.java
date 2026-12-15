package org.dlog.webapp.controllers;

import org.dlog.webapp.config.DLogRoles;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RestController;
import org.summerb.security.api.Roles;

@RestController
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG})
public class ActionsController {
  private final SpanRowService spanRowService;
  private final LogLinesIoService logLinesIoService;
  private final StoredLogsSizeCache sizeCache;
  private final ExceptionInstanceRowService exceptionInstanceRowService;
  private final ExceptionHashRowService exceptionHashRowService;

  public ActionsController(
      SpanRowService spanRowService,
      LogLinesIoService logLinesIoService,
      StoredLogsSizeCache sizeCache,
      ExceptionInstanceRowService exceptionInstanceRowService,
      ExceptionHashRowService exceptionHashRowService) {
    this.spanRowService = spanRowService;
    this.logLinesIoService = logLinesIoService;
    this.sizeCache = sizeCache;
    this.exceptionInstanceRowService = exceptionInstanceRowService;
    this.exceptionHashRowService = exceptionHashRowService;
  }

  @DeleteMapping("/maintenance/clear-all-logs")
  public void clearAllLogs() {
    // stupid workaround the fact that EasyCrud doesn't have method for delete all
    spanRowService.deleteByQuery(spanRowService.query().ne(SpanRow::getTraceId, "asd"));
    exceptionInstanceRowService.deleteByQuery(
        exceptionInstanceRowService.query().ne(ExceptionInstanceRow::getId, -1L));
    exceptionHashRowService.deleteByQuery(
        exceptionHashRowService.query().ne(ExceptionHashRow::getId, -1L));
    logLinesIoService.deleteAll();
    // Concurrent ingestion during deleteAll is inherently racy; a close after deletion reports 0.
    sizeCache.reset();
  }
}
