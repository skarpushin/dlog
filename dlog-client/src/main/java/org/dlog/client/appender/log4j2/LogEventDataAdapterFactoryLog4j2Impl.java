package org.dlog.client.appender.log4j2;

import org.apache.logging.log4j.core.LogEvent;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.appender.api.LogEventDataAdapterFactory;

public class LogEventDataAdapterFactoryLog4j2Impl implements LogEventDataAdapterFactory<LogEvent> {

  @Override
  public LogEventDataAdapter createAdapter(LogEvent logEvent) {
    return new LogEventDataAdapterLog4j2Impl(logEvent);
  }
}
