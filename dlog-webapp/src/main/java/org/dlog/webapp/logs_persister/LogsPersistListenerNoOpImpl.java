package org.dlog.webapp.logs_persister;

import java.util.List;
import org.dlog.webapp.db.rows.SpanRow;

/** Receives what the persister stored and does nothing with it. */
public final class LogsPersistListenerNoOpImpl implements LogsPersistListener {

  public static final LogsPersistListenerNoOpImpl INSTANCE = new LogsPersistListenerNoOpImpl();

  private LogsPersistListenerNoOpImpl() {}

  @Override
  public void eventsStored(List<PersistedEvent> events) {}

  @Override
  public void spanRowsWritten(List<SpanRow> rows) {}
}
