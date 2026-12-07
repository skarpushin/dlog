package org.dlog.webapp.controllers;

import org.dlog.webapp.config.DLogRoles;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RestController;
import org.summerb.security.api.Roles;

@RestController
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG})
public class ActionsController {
  private final SpanRowService spanRowService;
  private final LogLinesIoService logLinesIoService;

  public ActionsController(SpanRowService spanRowService, LogLinesIoService logLinesIoService) {
    this.spanRowService = spanRowService;
    this.logLinesIoService = logLinesIoService;
  }

  @DeleteMapping("/maintenance/clear-all-logs")
  public void clearAllLogs() {
    // stupid workaround the fact that EasyCrud doesn't have method for delete all
    spanRowService.deleteByQuery(spanRowService.query().ne(SpanRow::getTraceId, "asd"));
    logLinesIoService.deleteAll();
  }
}
