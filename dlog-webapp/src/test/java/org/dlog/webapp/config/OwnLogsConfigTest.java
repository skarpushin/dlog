package org.dlog.webapp.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.message.SimpleMessage;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.MicroserviceExecutionInfo;
import org.dlog.client.appender.impl.MicroserviceExecutionInfoStaticImpl;
import org.dlog.client.appender.log4j2.DLogAppender;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.inbound.via_own_server.handlers.PersistDispatcher;
import org.dlog.webapp.own_logs.NoPersistThreadFilter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.support.StaticApplicationContext;

class OwnLogsConfigTest {

  @Test
  void ownLogEventSender_leavesTheAppenderDisabledUntilTheApplicationIsReady()
      throws InterruptedException {
    // GIVEN
    DLogAppender appender = startAppender();
    RecordingPersistDispatcher persistDispatcher = new RecordingPersistDispatcher();
    OwnLogsConfig config = new OwnLogsConfig();
    LogEventData sentByTheSender = logEventData("sent by the sender");
    try {
      // WHEN
      LogEventSender sender = config.ownLogEventSender(persistDispatcher);
      sender.send(sentByTheSender);
      appender.append(logEvent("logged while the application starts"));

      // THEN
      assertSame(
          sentByTheSender,
          persistDispatcher.dispatched.poll(5, TimeUnit.SECONDS),
          "The sender must hand its events to the persistence");
      assertNull(
          appender.logEventSender,
          "The appender must get its sender only when the application is ready");
      assertNull(
          persistDispatcher.dispatched.poll(300, TimeUnit.MILLISECONDS),
          "Nothing logged before the application is ready may reach the persistence");
    } finally {
      stopAppender(appender);
    }
  }

  @Test
  void ownLogsEnabler_whenTheApplicationIsReady_enablesTheAppenderWithTheSenderAndTheFilter()
      throws InterruptedException {
    // GIVEN
    DLogAppender appender = startAppender();
    RecordingPersistDispatcher persistDispatcher = new RecordingPersistDispatcher();
    OwnLogsConfig config = new OwnLogsConfig();
    MicroserviceExecutionInfo microserviceExecutionInfo =
        new MicroserviceExecutionInfoStaticImpl("dlog", "1", null, "node");
    try {
      LogEventSender sender = config.ownLogEventSender(persistDispatcher);
      appender.append(logEvent("logged while the application starts"));

      // WHEN
      config
          .ownLogsEnabler(sender, microserviceExecutionInfo)
          .onApplicationEvent(applicationReadyEvent());

      // THEN
      assertSame(sender, appender.logEventSender, "The appender must deliver to the own sender");
      assertInstanceOf(NoPersistThreadFilter.class, appender.getFilter());
      LogEventData delivered = persistDispatcher.dispatched.poll(5, TimeUnit.SECONDS);
      assertNotNull(delivered, "The event buffered before must be delivered once ready");
      assertEquals("logged while the application starts", delivered.getMessage());
      assertEquals("dlog", delivered.getServiceName(), "The events must belong to DLog itself");
    } finally {
      stopAppender(appender);
    }
  }

  /** Builds the event which reports that the application is ready. */
  private static ApplicationReadyEvent applicationReadyEvent() {
    return new ApplicationReadyEvent(
        new SpringApplication(), new String[0], new StaticApplicationContext(), Duration.ZERO);
  }

  private static DLogAppender startAppender() {
    DLogAppender appender = DLogAppender.createAppender("ownLogsConfigTest", null);
    appender.start();
    return appender;
  }

  private static void stopAppender(DLogAppender appender) {
    appender.disable();
    appender.stop();
  }

  private static LogEvent logEvent(String message) {
    return Log4jLogEvent.newBuilder()
        .setLoggerName(OwnLogsConfigTest.class.getName())
        .setLevel(Level.INFO)
        .setThreadName("test")
        .setMessage(new SimpleMessage(message))
        .build();
  }

  private static LogEventData logEventData(String message) {
    LogEventData ret = new LogEventData();
    ret.setMessage(message);
    return ret;
  }

  /** Keeps every dispatched event in the order in which it arrives. */
  private static final class RecordingPersistDispatcher implements PersistDispatcher {
    private final BlockingQueue<LogEventData> dispatched = new LinkedBlockingQueue<>();

    @Override
    public void dispatch(LogEventData event, Runnable onComplete) {
      dispatched.add(event);
      onComplete.run();
    }

    @Override
    public void shutdown() {}
  }
}
