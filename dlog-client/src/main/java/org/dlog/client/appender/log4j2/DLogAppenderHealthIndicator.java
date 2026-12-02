package org.dlog.client.appender.log4j2;

import org.dlog.client.appender.api.LogEventBufferMetrics;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.LogEventSenderMetrics;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * Reports local buffering and sender metrics of a DLog appender.
 *
 * <p>The no-argument constructor targets the Log4j2 {@link DLogAppender#INSTANCE}; the {@link
 * #DLogAppenderHealthIndicator(LogEventBufferMetrics)} constructor can target any appender
 * implementing {@link LogEventBufferMetrics}, e.g. the Logback one.
 */
public class DLogAppenderHealthIndicator implements HealthIndicator {
  private final LogEventBufferMetrics metrics;

  public DLogAppenderHealthIndicator() {
    this(new DLogAppenderAdapter());
  }

  public DLogAppenderHealthIndicator(LogEventBufferMetrics metrics) {
    this.metrics = metrics;
  }

  @Override
  public Health health() {
    Health.Builder health =
        Health.up()
            .withDetail("Pending", metrics.getLogEventsCountPendingDispatch())
            .withDetail("Dispatched", metrics.getDispatchedEvents())
            .withDetail("Discarded", metrics.getDiscardedEvents());

    if (metrics.logEventSender() instanceof LogEventSenderMetrics senderMetrics) {
      health
          .withDetail("OutstandingWrites", senderMetrics.getOutstandingWrites())
          .withDetail("AcceptedWrites", senderMetrics.getAcceptedWrites())
          .withDetail("AsynchronousWriteFailures", senderMetrics.getAsynchronousWriteFailures());
    }

    return health.build();
  }

  private static class DLogAppenderAdapter implements LogEventBufferMetrics {
    @Override
    public long getLogEventsCountPendingDispatch() {
      return DLogAppender.INSTANCE.getLogEventsCountPendingDispatch();
    }

    @Override
    public long getDispatchedEvents() {
      return DLogAppender.INSTANCE.getDispatchedEvents();
    }

    @Override
    public long getDiscardedEvents() {
      return DLogAppender.INSTANCE.getDiscardedEvents();
    }

    @Override
    public LogEventSender logEventSender() {
      return DLogAppender.INSTANCE.logEventSender;
    }
  }
}
