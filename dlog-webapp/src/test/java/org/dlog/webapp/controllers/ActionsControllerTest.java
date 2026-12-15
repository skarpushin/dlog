package org.dlog.webapp.controllers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.summerb.easycrud.query.Query;
import org.summerb.methodCapturers.SerializableFunction;

class ActionsControllerTest {

  @Test
  @SuppressWarnings("unchecked")
  void clearAllLogsResetsSizeCacheAfterDeletingFiles() {
    SpanRowService spanRowService = mock(SpanRowService.class);
    ExceptionInstanceRowService exceptionInstanceRowService =
        mock(ExceptionInstanceRowService.class);
    ExceptionHashRowService exceptionHashRowService = mock(ExceptionHashRowService.class);
    LogLinesIoService logLinesIoService = mock(LogLinesIoService.class);
    StoredLogsSizeCache sizeCache = mock(StoredLogsSizeCache.class);
    Query<String, SpanRow> query = (Query<String, SpanRow>) mock(Query.class);
    Query<Long, ExceptionInstanceRow> exceptionQuery =
        (Query<Long, ExceptionInstanceRow>) mock(Query.class, Mockito.RETURNS_SELF);
    Query<Long, ExceptionHashRow> exceptionHashQuery =
        (Query<Long, ExceptionHashRow>) mock(Query.class, Mockito.RETURNS_SELF);
    doReturn(query).when(spanRowService).query();
    doReturn(query).when(query).ne(any(SerializableFunction.class), anyString());
    doReturn(exceptionQuery).when(exceptionInstanceRowService).query();
    doReturn(exceptionHashQuery).when(exceptionHashRowService).query();

    ActionsController controller =
        new ActionsController(
            spanRowService,
            logLinesIoService,
            sizeCache,
            exceptionInstanceRowService,
            exceptionHashRowService);

    controller.clearAllLogs();

    InOrder inOrder = inOrder(logLinesIoService, sizeCache);
    inOrder.verify(logLinesIoService).deleteAll();
    inOrder.verify(sizeCache).reset();
  }
}
