package org.dlog.webapp.own_logs.impl;

import com.google.common.base.Preconditions;
import java.util.List;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.inbound.via_own_server.handlers.PersistDispatcher;

/**
 * Delivers the log events of DLog itself to the persistence of its own server, through a method
 * call instead of a network connection. See {@link org.dlog.webapp.config.OwnLogsConfig} for the
 * place of this sender in the application.
 */
public class OwnLogEventSenderImpl implements LogEventSender {

  private final PersistDispatcher persistDispatcher;

  public OwnLogEventSenderImpl(PersistDispatcher persistDispatcher) {
    Preconditions.checkNotNull(persistDispatcher, "persistDispatcher required");
    this.persistDispatcher = persistDispatcher;
  }

  @Override
  public void send(LogEventData logEventData) {
    Preconditions.checkNotNull(logEventData, "logEventData required");
    // No in-flight capacity is reserved for an event sent this way, so its completion needs nothing
    persistDispatcher.dispatch(logEventData, () -> {});
  }

  @Override
  public void sendBatch(List<LogEventData> batch) {
    for (LogEventData logEventData : batch) {
      send(logEventData);
    }
  }
}
