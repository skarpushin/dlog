package org.dlog.webapp.controllers;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.dlog.webapp.logs_persister.StoredLogsService;
import org.junit.jupiter.api.Test;

class MaintenanceRestControllerTest {

  @Test
  void deleteAllTracesDeletesEveryStoredTrace() {
    StoredLogsService storedLogsService = mock(StoredLogsService.class);
    MaintenanceRestController controller = new MaintenanceRestController(storedLogsService);

    controller.deleteAllTraces();

    verify(storedLogsService).deleteAll();
  }
}
