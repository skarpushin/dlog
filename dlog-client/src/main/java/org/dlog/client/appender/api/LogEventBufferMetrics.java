package org.dlog.client.appender.api;

/**
 * Local buffering metrics exposed by a DLog appender, regardless of the logging framework it
 * belongs to (Log4j2, Logback, ...).
 *
 * <p>Primarily consumed by health indicators so monitoring can be pointed at whichever backend the
 * application uses.
 */
public interface LogEventBufferMetrics {

  /** Returns the number of events held in the local buffer for future dispatch. */
  long getLogEventsCountPendingDispatch();

  /** Returns the number of events accepted by the sender for asynchronous delivery. */
  long getDispatchedEvents();

  /** Returns the number of events discarded because the local memory threshold was exceeded. */
  long getDiscardedEvents();

  /** Returns the currently injected sender, or {@code null} when it is not yet injected. */
  LogEventSender logEventSender();
}
