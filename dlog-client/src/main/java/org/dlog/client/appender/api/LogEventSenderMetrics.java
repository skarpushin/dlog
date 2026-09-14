package org.dlog.client.appender.api;

/**
 * Optional operational metrics exposed by a log event sender.
 *
 * <p>Senders that can report asynchronous delivery state may implement this interface so that the
 * appender health indicator can include those metrics without depending on a sender implementation.
 */
public interface LogEventSenderMetrics {
  /** Returns the number of writes currently awaiting completion. */
  int getOutstandingWrites();

  /** Returns the cumulative number of events accepted for asynchronous writing. */
  long getAcceptedWrites();

  /** Returns the cumulative number of asynchronously completed writes that failed. */
  long getAsynchronousWriteFailures();
}
