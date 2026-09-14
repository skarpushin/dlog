package org.dlog.client.appender.log4j2;

import org.dlog.client.appender.api.LogEventSenderMetrics;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

public class DLogAppenderHealthIndicator implements HealthIndicator {
  @Override
  public Health health() {
    Health.Builder health =
        Health.up()
            .withDetail("Pending", DLogAppender.INSTANCE.getLogEventsCountPendingDispatch())
            .withDetail("Dispatched", DLogAppender.INSTANCE.getDispatchedEvents())
            .withDetail("Discarded", DLogAppender.INSTANCE.getDiscardedEvents());

    if (DLogAppender.INSTANCE.logEventSender instanceof LogEventSenderMetrics metrics) {
      health
          .withDetail("OutstandingWrites", metrics.getOutstandingWrites())
          .withDetail("AcceptedWrites", metrics.getAcceptedWrites())
          .withDetail("AsynchronousWriteFailures", metrics.getAsynchronousWriteFailures());
    }

    return health.build();
  }
}
