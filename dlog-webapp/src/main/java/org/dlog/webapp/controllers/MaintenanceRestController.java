package org.dlog.webapp.controllers;

import org.dlog.webapp.logs_persister.StoredLogsService;
import org.dlog.webapp.security.DLogRoles;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RestController;
import org.summerb.security.api.Roles;

/** Exposes the maintenance actions on the stored logs as a JSON API. */
@RestController
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG_CONFIGURE})
public class MaintenanceRestController {
  private final StoredLogsService storedLogsService;

  public MaintenanceRestController(StoredLogsService storedLogsService) {
    this.storedLogsService = storedLogsService;
  }

  /** Deletes every stored trace, see {@link StoredLogsService#deleteAll()}. */
  @DeleteMapping("/api/traces")
  public void deleteAllTraces() {
    storedLogsService.deleteAll();
  }
}
