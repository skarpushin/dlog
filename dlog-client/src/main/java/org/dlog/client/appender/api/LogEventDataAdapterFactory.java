package org.dlog.client.appender.api;

/**
 * Creates a {@link LogEventDataAdapter} for one logging-framework event record.
 *
 * @param <T> logging framework event type
 */
public interface LogEventDataAdapterFactory<T> {

  LogEventDataAdapter createAdapter(T logEvent);
}
