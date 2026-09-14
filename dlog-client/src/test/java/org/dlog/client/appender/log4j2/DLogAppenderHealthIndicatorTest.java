package org.dlog.client.appender.log4j2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Map;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.LogEventSenderMetrics;
import org.dlog.shared.dto.LogEventData;
import org.junit.jupiter.api.Test;

class DLogAppenderHealthIndicatorTest {
  @Test
  void includesOptionalSenderMetrics() {
    DLogAppender appender = new DLogAppender("test", null, null, true);
    appender.logEventSender = new MetricsSender(7, 42, 3);

    Map<String, Object> details = new DLogAppenderHealthIndicator().health().getDetails();

    assertEquals(0L, details.get("Pending"));
    assertEquals(0L, details.get("Dispatched"));
    assertEquals(0L, details.get("Discarded"));
    assertEquals(7, details.get("OutstandingWrites"));
    assertEquals(42L, details.get("AcceptedWrites"));
    assertEquals(3L, details.get("AsynchronousWriteFailures"));
  }

  @Test
  void omitsOptionalSenderMetricsWhenSenderDoesNotExposeThem() {
    DLogAppender appender = new DLogAppender("test", null, null, true);
    appender.logEventSender = data -> {};

    Map<String, Object> details = new DLogAppenderHealthIndicator().health().getDetails();

    assertFalse(details.containsKey("OutstandingWrites"));
    assertFalse(details.containsKey("AcceptedWrites"));
    assertFalse(details.containsKey("AsynchronousWriteFailures"));
  }

  private record MetricsSender(int outstandingWrites, long acceptedWrites, long failures)
      implements LogEventSender, LogEventSenderMetrics {
    @Override
    public void send(LogEventData logEventData) {}

    @Override
    public int getOutstandingWrites() {
      return outstandingWrites;
    }

    @Override
    public long getAcceptedWrites() {
      return acceptedWrites;
    }

    @Override
    public long getAsynchronousWriteFailures() {
      return failures;
    }
  }
}
