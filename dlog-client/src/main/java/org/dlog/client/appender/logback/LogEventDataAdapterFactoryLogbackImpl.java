package org.dlog.client.appender.logback;

import ch.qos.logback.classic.spi.ILoggingEvent;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.appender.api.LogEventDataAdapterFactory;

public class LogEventDataAdapterFactoryLogbackImpl
    implements LogEventDataAdapterFactory<ILoggingEvent> {

  @Override
  public LogEventDataAdapter createAdapter(ILoggingEvent logEvent) {
    return new LogEventDataAdapterLogbackImpl(logEvent);
  }
}
