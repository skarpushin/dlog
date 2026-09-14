package org.dlog.client.appender.api;

/**
 * @param <T> type of log event record
 */
public interface LogEventDataAdapterFactory<T> {

  LogEventDataAdapter createAdapter(T logEvent);
}
