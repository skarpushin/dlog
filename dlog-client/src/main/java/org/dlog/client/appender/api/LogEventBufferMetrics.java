package org.dlog.client.appender.api;

/**
 * Local buffering metrics exposed by a DLog appender, regardless of the logging framework it
 * belongs to (Log4j2, Logback, ...).
 *
 * <p>Primarily consumed by health indicators so monitoring can be pointed at whichever backend the
 * application uses.
 */
public interface LogEventBufferMetrics {

  /**
   * @return number of events not yet dispatched or discarded by the appender's local buffer
   */
  long getLogEventsCountPendingDispatch();

  /**
   * @return number of events accepted by the configured sender; asynchronous acceptance, not
   *     persistence
   */
  long getDispatchedEvents();

  /**
   * @return number of events discarded after the local memory threshold was exceeded
   */
  long getDiscardedEvents();

  /**
   * @return the currently injected sender, or {@code null} when not yet injected
   */
  LogEventSender logEventSender();
}
