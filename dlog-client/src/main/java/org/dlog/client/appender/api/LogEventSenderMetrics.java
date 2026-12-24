package org.dlog.client.appender.api;

/**
 * Optional operational metrics exposed by a log event sender.
 *
 * <p>Senders that can report asynchronous delivery state may implement this interface so that the
 * appender health indicator can include those metrics without depending on a sender implementation.
 */
public interface LogEventSenderMetrics {
  int getOutstandingWrites();

  long getAcceptedWrites();

  long getAsynchronousWriteFailures();
}
