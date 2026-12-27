package org.dlog.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.slf4j.Log4jLoggerFactory;
import org.dlog.client.appender.log4j2.LogEventDataAdapterLog4j2Impl;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.LogSpanRunner;
import org.dlog.client.code.LogSpanRunnerImpl;
import org.dlog.client.code.aop.DLogExceptionHandling;
import org.dlog.client.code.aop.DLogTrace;
import org.dlog.client.code.aop.EnableDLogAopBasedMethodsLogging;
import org.dlog.client.code.api.DLogContextKeys;
import org.dlog.client.code.api.LogSpan;
import org.dlog.shared.dto.ExceptionDescription;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Verifies, with Log4j2 as the SLF4J provider (this module binds SLF4J to Log4j2 alone), the
 * records that DLog writes about an action that failed: the ones of {@link
 * org.dlog.client.code.LogSpanRunner} and the one of a {@link DLogTrace} method. Each record has to
 * carry the exception, so that the chain of it reaches the DLog server and the span shows as
 * failed.
 */
class DLogOwnFailureRecordsLog4j2Test {

  @BeforeAll
  static void log4j2IsTheSlf4jProvider() {
    assertInstanceOf(
        Log4jLoggerFactory.class,
        LoggerFactory.getILoggerFactory(),
        "Log4j2 has to be the SLF4J provider here: it is the one that does not take a trailing"
            + " throwable for the cause of a record");
  }

  @Test
  void runNoThrow_failingWork_recordCarriesTheExceptionAndTheFailureEndsThere() {
    // GIVEN: what the runner records under the logger of its own class
    try (RecordsLogged records = RecordsLogged.of(LogSpanRunnerImpl.class)) {
      IllegalStateException failure = failureWithCause();
      AtomicReference<LogSpan> spanInside = new AtomicReference<>();

      // WHEN
      DLogContextHolder.nestedSpanRunner()
          .runNoThrow(
              "load stock",
              () -> {
                spanInside.set(DLogContextHolder.get());
                throw failure;
              });

      // THEN: the failure ends there, and its record at ERROR carries the exception with its cause
      assertEquals(1, records.events.size());
      assertFailureRecord(
          records.events.get(0), Level.ERROR, "load stock", spanInside.get(), failure);
      assertNull(DLogContextHolder.getIfPresent());
    }
  }

  @Test
  void run_failingWork_recordCarriesTheExceptionAndTheFailureIsRethrown() {
    // GIVEN
    try (RecordsLogged records = RecordsLogged.of(LogSpanRunnerImpl.class)) {
      LogSpanRunner runner = DLogContextHolder.nestedSpanRunner();
      IllegalStateException failure = failureWithCause();
      AtomicReference<LogSpan> spanInside = new AtomicReference<>();

      // WHEN
      IllegalStateException thrown =
          assertThrows(
              IllegalStateException.class,
              () ->
                  runner.run(
                      "load stock",
                      () -> {
                        spanInside.set(DLogContextHolder.get());
                        throw failure;
                      }));

      // THEN: the failure goes on to the caller, and its record at WARN carries the exception
      assertSame(failure, thrown);
      assertEquals(1, records.events.size());
      assertFailureRecord(
          records.events.get(0), Level.WARN, "load stock", spanInside.get(), failure);
      assertNull(DLogContextHolder.getIfPresent());
    }
  }

  @Test
  void runChecked_failingWorkWithAnotherLoggerAndLevel_recordGoesThereWithTheException() {
    // GIVEN: a runner that reports under the logger of another class, at ERROR
    try (RecordsLogged records = RecordsLogged.of(ReportsElsewhere.class)) {
      LogSpanRunner runner =
          DLogContextHolder.nestedSpanRunner()
              .withLogger(ReportsElsewhere.class)
              .withLogLevel(org.slf4j.event.Level.ERROR);
      AtomicReference<LogSpan> spanInside = new AtomicReference<>();

      // WHEN: the work fails with a checked exception
      IOException thrown =
          assertThrows(
              IOException.class,
              () ->
                  runner.runChecked(
                      "read stock",
                      () -> {
                        spanInside.set(DLogContextHolder.get());
                        throw new IOException("the storage is down");
                      }));

      // THEN: the failure goes on to the caller, and its record is where the runner was told to
      // put it, carrying the exception
      assertEquals("the storage is down", thrown.getMessage());
      assertEquals(1, records.events.size());
      assertEquals(ReportsElsewhere.class.getName(), records.events.get(0).getLoggerName());
      assertFailureRecord(
          records.events.get(0), Level.ERROR, "read stock", spanInside.get(), thrown);
      assertNull(DLogContextHolder.getIfPresent());
    }
  }

  @Test
  void dLogTraceMethod_failingCall_recordCarriesTheExceptionAndTheFailureEndsThere() {
    // GIVEN: a traced method whose failures end in it, and what it records under its own class
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingEnabled.class);
        RecordsLogged records = RecordsLogged.of(FailingLoader.class)) {
      FailingLoader loader = context.getBean(FailingLoader.class);
      IllegalStateException failure = failureWithCause();

      // WHEN
      loader.load(failure);

      // THEN: the call returns, and its record at ERROR carries the exception in the span of the
      // method
      assertEquals(1, records.events.size());
      assertFailureRecord(
          records.events.get(0),
          Level.ERROR,
          "load stock",
          FailingLoader.spanInside.get(),
          failure);
      assertNull(DLogContextHolder.getIfPresent());
    }
  }

  private static IllegalStateException failureWithCause() {
    return new IllegalStateException("the action failed", new IOException("the storage is down"));
  }

  /**
   * Checks that the record of a failed action has the given level, names the action, was written in
   * the given span and carries the failure with each of its causes.
   */
  private static void assertFailureRecord(
      LogEvent event, Level level, String action, LogSpan span, Throwable failure) {
    assertEquals(level, event.getLevel());
    assertEquals("Action '" + action + "' failed", event.getMessage().getFormattedMessage());
    // written in the span of the action
    assertEquals(span.getTraceId(), event.getContextData().getValue(DLogContextKeys.DLOG_TRACE_ID));
    assertEquals(span.getSpanId(), event.getContextData().getValue(DLogContextKeys.DLOG_SPAN_ID));
    assertEquals(action, event.getContextData().getValue(DLogContextKeys.DLOG_ACTION));
    // the exception with each of its causes, the way the DLog server receives it
    ExceptionDescription[] chain = new LogEventDataAdapterLog4j2Impl(event).getExceptionsChain();
    assertNotNull(chain, "the record has to carry the exception");
    assertEquals(messagesOf(failure), messagesOf(chain));
  }

  private static List<String> messagesOf(Throwable failure) {
    List<String> ret = new ArrayList<>();
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      ret.add(cause.getMessage());
    }
    return ret;
  }

  private static List<String> messagesOf(ExceptionDescription[] chain) {
    return Arrays.stream(chain).map(ExceptionDescription::getMessage).collect(Collectors.toList());
  }

  /** Stands in for the class in whose name an application wants its exceptions reported. */
  static class ReportsElsewhere {}

  @Configuration
  @EnableDLogAopBasedMethodsLogging
  static class TracingEnabled {

    @Bean
    FailingLoader failingLoader() {
      return new FailingLoader();
    }
  }

  /** A traced method whose failure ends in it; remembers the span it ran in. */
  static class FailingLoader {
    static final AtomicReference<LogSpan> spanInside = new AtomicReference<>();

    @DLogTrace(
        value = "load stock",
        exceptionHandling = DLogExceptionHandling.NO_THROW,
        exceptionLogLevel = org.slf4j.event.Level.ERROR)
    public void load(IllegalStateException failure) {
      spanInside.set(DLogContextHolder.get());
      throw failure;
    }
  }

  /**
   * Collects, while it is open, what is logged under the given loggers. Nothing of it reaches the
   * loggers above, so the appenders of the application's configuration stay out of it.
   */
  private static final class RecordsLogged extends AbstractAppender implements AutoCloseable {
    private final LoggerContext logging;
    private final List<LoggerConfig> loggerConfigs = new ArrayList<>();
    private final List<LogEvent> events = new CopyOnWriteArrayList<>();

    private RecordsLogged(LoggerContext logging) {
      super("records-logged-while-the-test-runs", null, null, true, Property.EMPTY_ARRAY);
      this.logging = logging;
    }

    static RecordsLogged of(Class<?>... loggedUnder) {
      LoggerContext logging = (LoggerContext) LogManager.getContext(false);
      RecordsLogged ret = new RecordsLogged(logging);
      org.apache.logging.log4j.core.config.Configuration configuration = logging.getConfiguration();
      for (Class<?> loggerClass : loggedUnder) {
        LoggerConfig loggerConfig = new LoggerConfig(loggerClass.getName(), Level.TRACE, false);
        loggerConfig.addAppender(ret, Level.TRACE, null);
        configuration.addLogger(loggerClass.getName(), loggerConfig);
        ret.loggerConfigs.add(loggerConfig);
      }
      ret.start();
      logging.updateLoggers();
      return ret;
    }

    @Override
    public void close() {
      org.apache.logging.log4j.core.config.Configuration configuration = logging.getConfiguration();
      for (LoggerConfig loggerConfig : loggerConfigs) {
        loggerConfig.removeAppender(getName());
        configuration.removeLogger(loggerConfig.getName());
      }
      logging.updateLoggers();
      stop();
    }

    @Override
    public void append(LogEvent event) {
      events.add(event.toImmutable());
    }
  }
}
