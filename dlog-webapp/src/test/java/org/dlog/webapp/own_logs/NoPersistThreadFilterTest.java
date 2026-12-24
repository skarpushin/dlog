package org.dlog.webapp.own_logs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.message.SimpleMessage;
import org.dlog.client.appender.impl.LogEventDataMapperImpl;
import org.dlog.client.appender.impl.MicroserviceExecutionInfoStaticImpl;
import org.dlog.client.appender.log4j2.DLogAppender;
import org.dlog.client.appender.log4j2.LogEventDataAdapterFactoryLog4j2Impl;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.LogSpan;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.inbound.via_own_server.handlers.ShardedPersistDispatcher;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.own_logs.impl.OwnLogEventSenderImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

class NoPersistThreadFilterTest {
  private static final String LOGGER_NAME = "org.dlog.webapp.own_logs.filter-test";

  private final NoPersistThreadFilter filter = new NoPersistThreadFilter();

  @ParameterizedTest
  @ValueSource(
      strings = {
        "dlog-persist-shard-0",
        "dlog-persist-shard-1-span",
        "dlog-persist-shard-1-exception",
        "dlog-persist-shard-1-file",
        "DLogAppender sender thread"
      })
  void filter_eventOnThreadMovingLogEvents_isDenied(String threadName) {
    // WHEN
    Filter.Result result = filter.filter(logEventOnThread(threadName));

    // THEN
    assertEquals(Filter.Result.DENY, result);
  }

  @Test
  void filter_eventOnAnotherThread_isNeutral() {
    // WHEN
    Filter.Result result = filter.filter(logEventOnThread("http-nio-8080-exec-3"));

    // THEN
    assertEquals(Filter.Result.NEUTRAL, result);
  }

  /**
   * Persisting an event can make the persisting thread log. Sent back, that line would be persisted
   * again and log again without end, so it must not reach the appender.
   */
  @Test
  void warningLoggedWhilePersisting_isNotSentBack() throws Exception {
    // GIVEN
    PersistServiceLoggingWarning persistService = new PersistServiceLoggingWarning();
    ShardedPersistDispatcher persistDispatcher =
        new ShardedPersistDispatcher(persistService, 1, 10);
    LoggerContext loggerContext = (LoggerContext) LogManager.getContext(false);
    Configuration configuration = loggerContext.getConfiguration();
    LoggerConfig loggerConfig = new LoggerConfig(LOGGER_NAME, Level.INFO, false);
    DLogAppender appender = DLogAppender.createAppender("ownLogsTest", null);
    appender.start();
    appender.addFilter(filter);
    configuration.addAppender(appender);
    loggerConfig.addAppender(appender, Level.INFO, null);
    configuration.addLogger(LOGGER_NAME, loggerConfig);
    loggerContext.updateLoggers();
    try {
      appender.setLogEventDataAdapterFactory(new LogEventDataAdapterFactoryLog4j2Impl());
      appender.setLogEventSender(new OwnLogEventSenderImpl(persistDispatcher));
      appender.setLogEventDataMapper(
          new LogEventDataMapperImpl(
              new MicroserviceExecutionInfoStaticImpl("own-logs-test", "1", null, "node")));

      // WHEN
      appender.enable();
      try (LogSpan ignored = DLogContextHolder.rootSpan("own-logs-test")) {
        LogManager.getLogger(LOGGER_NAME).info("first event");
      }

      // THEN: only the first event is persisted, the warning about it does not come back
      await("the first event to be persisted", () -> persistService.persistedEvents.size() >= 1);
      Thread.sleep(300);
      assertEquals(List.of("first event"), messagesOf(persistService.persistedEvents));
    } finally {
      appender.disable();
      persistDispatcher.shutdown();
      configuration.removeLogger(LOGGER_NAME);
      configuration.getAppenders().remove("ownLogsTest");
      loggerContext.updateLoggers();
      appender.stop();
    }
  }

  private static LogEvent logEventOnThread(String threadName) {
    return Log4jLogEvent.newBuilder()
        .setLoggerName("test")
        .setLevel(Level.INFO)
        .setThreadName(threadName)
        .setMessage(new SimpleMessage("test message"))
        .build();
  }

  private static List<String> messagesOf(List<LogEventData> events) {
    List<String> ret = new ArrayList<>(events.size());
    for (LogEventData event : events) {
      ret.add(event.getMessage());
    }
    return ret;
  }

  private static void await(String description, BooleanSupplier condition)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + 5_000;
    while (System.currentTimeMillis() < deadline) {
      if (condition.getAsBoolean()) {
        return;
      }
      Thread.sleep(20);
    }
    fail("Timed out waiting for " + description);
  }

  /** Persists nothing and logs a warning for every batch it receives, like a failing storage. */
  private static final class PersistServiceLoggingWarning implements LogsPersistService {
    private final List<LogEventData> persistedEvents = new CopyOnWriteArrayList<>();
    private final Logger log = LoggerFactory.getLogger(LOGGER_NAME);

    @Override
    public void persist(LogEventData dto) {
      persistAll(List.of(dto));
    }

    @Override
    public void persistAll(Collection<LogEventData> events) {
      persistedEvents.addAll(events);
      log.warn("Persist failed for trace {}", events.iterator().next().getTraceId());
    }
  }
}
