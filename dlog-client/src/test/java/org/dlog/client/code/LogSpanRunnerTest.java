package org.dlog.client.code;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import org.dlog.client.code.api.DLogContextKeys;
import org.dlog.client.code.api.LogSpan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * Verifies {@link LogSpanRunner}: the runner of {@link DLogContextHolder#nestedSpanRunner()} runs
 * the work in a child of the span it is bound to, the one of {@link
 * DLogContextHolder#sameSpanRunner()} in that same span again, and either way the span is closed
 * afterwards.
 */
class LogSpanRunnerTest {

  @AfterEach
  void clearMdc() {
    for (String key :
        List.of(
            DLogContextKeys.DLOG_TRACE_ID,
            DLogContextKeys.DLOG_SPAN_ID,
            DLogContextKeys.DLOG_PARENT_SPAN_ID,
            DLogContextKeys.DLOG_ACTION,
            DLogContextKeys.DLOG_IP,
            DLogContextKeys.DLOG_USER,
            DLogContextKeys.DLOG_TENANT_ID)) {
      MDC.remove(key);
    }
  }

  @Test
  void sameRunnerRunsTheWorkInTheSameSpanNotInAChildOne() {
    try (LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      AtomicReference<LogSpan> spanInside = new AtomicReference<>();
      AtomicReference<String> actionInside = new AtomicReference<>();

      DLogContextHolder.sameSpanRunner()
          .run("inner", () -> captureCurrent(spanInside, actionInside));

      assertSameSpan(outer, spanInside.get());
      assertEquals("inner", actionInside.get());
      // the outer span is current again, with its own action restored
      assertSame(outer, DLogContextHolder.get());
      assertEquals("outer", MDC.get(DLogContextKeys.DLOG_ACTION));
    }
    assertNothingLeftOpen();
  }

  @Test
  void nestedRunnerRunsTheWorkInAChildSpan() {
    try (LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      AtomicReference<LogSpan> spanInside = new AtomicReference<>();

      DLogContextHolder.nestedSpanRunner()
          .run("child", () -> spanInside.set(DLogContextHolder.get()));

      assertEquals(outer.getTraceId(), spanInside.get().getTraceId());
      assertEquals(outer.getSpanId(), spanInside.get().getParentSpanId());
      assertNotEquals(outer.getSpanId(), spanInside.get().getSpanId());
      assertSame(outer, DLogContextHolder.get());
    }
    assertNothingLeftOpen();
  }

  @Test
  void sameRunnerWithoutASpanRunsInARootSpan() {
    assertNull(DLogContextHolder.getIfPresent());
    AtomicReference<LogSpan> spanInside = new AtomicReference<>();
    AtomicReference<String> actionInside = new AtomicReference<>();

    DLogContextHolder.sameSpanRunner()
        .run("standalone", () -> captureCurrent(spanInside, actionInside));

    assertNotNull(spanInside.get());
    assertNull(spanInside.get().getParentSpanId(), "root span has no parent");
    assertEquals(spanInside.get().getTraceId(), spanInside.get().getSpanId());
    assertEquals("standalone", actionInside.get());
    assertNothingLeftOpen();
  }

  @Test
  void sameRunnerStaysBoundToTheSpanItWasObtainedIn() {
    AtomicReference<LogSpan> outer = new AtomicReference<>();
    LogSpanRunner runner;
    try (LogSpan span = DLogContextHolder.rootSpan("outer")) {
      outer.set(span);
      runner = DLogContextHolder.sameSpanRunner();
    }

    // the original span is closed already; the runner continues it rather than opening a root one
    AtomicReference<LogSpan> spanInside = new AtomicReference<>();
    runner.run("later", () -> spanInside.set(DLogContextHolder.get()));

    assertSameSpan(outer.get(), spanInside.get());
    assertNothingLeftOpen();
  }

  @Test
  void wrappedBySameRunnerContinuesTheSameSpanOnAnotherThread() throws Exception {
    try (LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      AtomicReference<LogSpan> spanInside = new AtomicReference<>();
      AtomicReference<String> actionInside = new AtomicReference<>();
      Runnable elsewhere =
          DLogContextHolder.sameSpanRunner()
              .wrap("elsewhere", () -> captureCurrent(spanInside, actionInside));

      runOnAnotherThread(elsewhere);

      assertSameSpan(outer, spanInside.get());
      assertEquals("elsewhere", actionInside.get());
    }
  }

  @Test
  void wrappedByNestedRunnerOpensAChildSpanOnAnotherThread() throws Exception {
    try (LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      AtomicReference<LogSpan> spanInside = new AtomicReference<>();
      Runnable elsewhere =
          DLogContextHolder.nestedSpanRunner()
              .wrap("elsewhere", () -> spanInside.set(DLogContextHolder.get()));

      runOnAnotherThread(elsewhere);

      assertEquals(outer.getTraceId(), spanInside.get().getTraceId());
      assertEquals(outer.getSpanId(), spanInside.get().getParentSpanId());
      assertNotEquals(outer.getSpanId(), spanInside.get().getSpanId());
    }
  }

  @Test
  void failureInSameSpanIsLoggedWithTheSpanAndRethrown() {
    List<ILoggingEvent> logged = watchSpanFailures();
    try (LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      IllegalStateException failure = new IllegalStateException("boom");

      assertThrows(
          IllegalStateException.class,
          () ->
              DLogContextHolder.sameSpanRunner()
                  .run(
                      "failing",
                      () -> {
                        throw failure;
                      }));

      assertEquals(1, logged.size());
      assertEquals(Level.WARN, logged.get(0).getLevel());
      assertLoggedInSpan(logged.get(0), outer, "failing", failure);
      assertSame(outer, DLogContextHolder.get());
    }
    assertNothingLeftOpen();
  }

  @Test
  void checkedFailureInSameSpanIsLoggedAndRethrown() {
    List<ILoggingEvent> logged = watchSpanFailures();
    try (LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      IOException failure = new IOException("boom");

      Exception thrown =
          assertThrows(
              IOException.class,
              () ->
                  DLogContextHolder.sameSpanRunner()
                      .runChecked(
                          "failing",
                          () -> {
                            throw failure;
                          }));

      assertSame(failure, thrown);
      assertEquals(1, logged.size());
      assertEquals(Level.WARN, logged.get(0).getLevel());
      assertLoggedInSpan(logged.get(0), outer, "failing", failure);
    }
    assertNothingLeftOpen();
  }

  @Test
  void failureInSameSpanNoThrowIsLoggedAtErrorAndSwallowed() {
    List<ILoggingEvent> logged = watchSpanFailures();
    try (LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      IOException failure = new IOException("boom");
      LogSpanRunner runner = DLogContextHolder.sameSpanRunner();

      runner.runNoThrow(
          "failing",
          () -> {
            throw failure;
          });
      runner
          .wrapNoThrow(
              "failing-wrapped",
              () -> {
                throw failure;
              })
          .run();

      assertEquals(2, logged.size());
      assertEquals(Level.ERROR, logged.get(0).getLevel());
      assertEquals(Level.ERROR, logged.get(1).getLevel());
      assertLoggedInSpan(logged.get(0), outer, "failing", failure);
      assertLoggedInSpan(logged.get(1), outer, "failing-wrapped", failure);
      assertSame(outer, DLogContextHolder.get());
    }
    assertNothingLeftOpen();
  }

  @Test
  void failureInNestedSpanIsLoggedInTheChildSpan() {
    List<ILoggingEvent> logged = watchSpanFailures();
    try (LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      LogSpanRunner runner = DLogContextHolder.nestedSpanRunner();

      assertThrows(
          IllegalStateException.class,
          () ->
              runner.run(
                  "failing-rethrown",
                  () -> {
                    throw new IllegalStateException("boom");
                  }));
      runner.runNoThrow(
          "failing-swallowed",
          () -> {
            throw new IOException("boom");
          });

      assertEquals(2, logged.size());
      assertEquals(Level.WARN, logged.get(0).getLevel());
      assertEquals(Level.ERROR, logged.get(1).getLevel());
      // logged in the child span: same trace, but not the outer span ID
      for (ILoggingEvent event : logged) {
        assertEquals(
            outer.getTraceId(), event.getMDCPropertyMap().get(DLogContextKeys.DLOG_TRACE_ID));
        assertNotEquals(
            outer.getSpanId(), event.getMDCPropertyMap().get(DLogContextKeys.DLOG_SPAN_ID));
      }
      assertEquals(
          "failing-rethrown", logged.get(0).getMDCPropertyMap().get(DLogContextKeys.DLOG_ACTION));
      assertEquals(
          "failing-swallowed", logged.get(1).getMDCPropertyMap().get(DLogContextKeys.DLOG_ACTION));
    }
    assertNothingLeftOpen();
  }

  @Test
  void withLogLevelAppliesToRethrownAndSwallowedExceptionsAlike() {
    // GIVEN
    List<ILoggingEvent> logged = watchSpanFailures();
    try (LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      LogSpanRunner runner =
          DLogContextHolder.nestedSpanRunner().withLogLevel(org.slf4j.event.Level.INFO);

      // WHEN
      assertThrows(
          IllegalStateException.class,
          () ->
              runner.run(
                  "rethrown",
                  () -> {
                    throw new IllegalStateException("boom");
                  }));
      runner.runNoThrow(
          "swallowed",
          () -> {
            throw new IOException("boom");
          });

      // THEN: still rethrown on the one hand and swallowed on the other, both reported at INFO
      assertEquals(List.of(Level.INFO, Level.INFO), levelsOf(logged));
      assertEquals(List.of("rethrown", "swallowed"), actionsOf(logged));
      assertSame(outer, DLogContextHolder.get());
    }
    assertNothingLeftOpen();
  }

  @Test
  void withLoggerReportsExceptionsUnderTheLoggerOfTheGivenClass() {
    // GIVEN
    List<ILoggingEvent> ownRecords = watchSpanFailures();
    List<ILoggingEvent> reported = watchLogsOf(ReportsElsewhere.class);
    try (LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      LogSpanRunner runner = DLogContextHolder.sameSpanRunner().withLogger(ReportsElsewhere.class);
      IOException exception = new IOException("boom");

      // WHEN
      runner.runNoThrow(
          "swallowed",
          () -> {
            throw exception;
          });

      // THEN: under the logger of the given class, at the level that is the default
      assertTrue(ownRecords.isEmpty());
      assertEquals(List.of(Level.ERROR), levelsOf(reported));
      assertEquals(ReportsElsewhere.class.getName(), reported.get(0).getLoggerName());
      assertLoggedInSpan(reported.get(0), outer, "swallowed", exception);
    }
    assertNothingLeftOpen();
  }

  @Test
  void withLoggerAcceptsALoggerThatIsAtHand() {
    // GIVEN
    List<ILoggingEvent> ownRecords = watchSpanFailures();
    List<ILoggingEvent> reported = watchLogsOf(ReportsElsewhere.class);
    Logger logger = LoggerFactory.getLogger(ReportsElsewhere.class);
    try (LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      LogSpanRunner runner = DLogContextHolder.sameSpanRunner().withLogger(logger);
      IOException exception = new IOException("boom");

      // WHEN
      assertThrows(
          IllegalStateException.class,
          () ->
              runner.run(
                  "rethrown",
                  () -> {
                    throw new IllegalStateException("boom");
                  }));
      runner.runNoThrow(
          "swallowed",
          () -> {
            throw exception;
          });

      // THEN: both records go to the logger that was given, at their default levels
      assertTrue(ownRecords.isEmpty());
      assertEquals(List.of(Level.WARN, Level.ERROR), levelsOf(reported));
      assertEquals(ReportsElsewhere.class.getName(), reported.get(0).getLoggerName());
      assertLoggedInSpan(reported.get(1), outer, "swallowed", exception);
    }
    assertNothingLeftOpen();
  }

  @Test
  void withMethodsChangeTheGivenRunnerAndReturnIt() {
    // GIVEN
    List<ILoggingEvent> ownRecords = watchSpanFailures();
    List<ILoggingEvent> reported = watchLogsOf(ReportsElsewhere.class);
    LogSpanRunner runner = DLogContextHolder.nestedSpanRunner();

    // WHEN
    LogSpanRunner returned =
        runner.withLogLevel(org.slf4j.event.Level.ERROR).withLogger(ReportsElsewhere.class);
    assertThrows(
        IllegalStateException.class,
        () ->
            runner.run(
                "after-the-settings",
                () -> {
                  throw new IllegalStateException("boom");
                }));

    // THEN: it is the given runner, and it reports under the given class at ERROR from now on
    assertSame(runner, returned);
    assertTrue(ownRecords.isEmpty());
    assertEquals(List.of(Level.ERROR), levelsOf(reported));
    assertEquals(List.of("after-the-settings"), actionsOf(reported));
    assertNothingLeftOpen();
  }

  @Test
  void withLogLevelAndWithLoggerCarryOverToTheWrappedAndContinuationVariants() {
    // GIVEN
    List<ILoggingEvent> reported = watchLogsOf(ReportsElsewhere.class);
    LogSpanRunner runner =
        DLogContextHolder.nestedSpanRunner()
            .withLogLevel(org.slf4j.event.Level.INFO)
            .withLogger(ReportsElsewhere.class);
    Runnable wrapped =
        runner.wrap(
            "wrapped",
            () -> {
              throw new IllegalStateException("boom");
            });
    BiConsumer<String, Throwable> continuation =
        runner.runNoThrowOnCompletion(
            "after-stage",
            (result, exception) -> {
              throw new IllegalStateException("boom");
            });

    // WHEN
    assertThrows(IllegalStateException.class, wrapped::run);
    continuation.accept("result-1", null);

    // THEN
    assertEquals(List.of(Level.INFO, Level.INFO), levelsOf(reported));
    assertEquals(List.of("wrapped", "after-stage"), actionsOf(reported));
    assertNothingLeftOpen();
  }

  @Test
  void withMethodsRejectNullAndLeaveTheRunnerAsItIs() {
    // GIVEN
    List<ILoggingEvent> logged = watchSpanFailures();
    LogSpanRunner runner = DLogContextHolder.nestedSpanRunner();

    // WHEN
    NullPointerException withoutLevel =
        assertThrows(NullPointerException.class, () -> runner.withLogLevel(null));
    NullPointerException withoutClass =
        assertThrows(NullPointerException.class, () -> runner.withLogger((Class<?>) null));
    NullPointerException withoutLogger =
        assertThrows(NullPointerException.class, () -> runner.withLogger((Logger) null));
    runner.runNoThrow(
        "after-the-rejections",
        () -> {
          throw new IOException("boom");
        });

    // THEN: each message names the missing argument, and the runner reports as it did before
    assertEquals("level required", withoutLevel.getMessage());
    assertEquals("clazz required", withoutClass.getMessage());
    assertEquals("logger required", withoutLogger.getMessage());
    assertEquals(List.of(Level.ERROR), levelsOf(logged));
    assertEquals(LogSpanRunnerImpl.class.getName(), logged.get(0).getLoggerName());
    assertNothingLeftOpen();
  }

  @Test
  void completionInSameSpanRunsTheContinuationInTheSameSpan() {
    try (LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      AtomicReference<LogSpan> spanInside = new AtomicReference<>();
      AtomicReference<String> actionInside = new AtomicReference<>();
      AtomicReference<String> resultInside = new AtomicReference<>();
      AtomicReference<Throwable> failureInside = new AtomicReference<>();
      IOException upstream = new IOException("upstream");
      BiConsumer<String, Throwable> continuation =
          DLogContextHolder.sameSpanRunner()
              .runOnCompletion(
                  "after-stage",
                  (result, failure) -> {
                    captureCurrent(spanInside, actionInside);
                    resultInside.set(result);
                    failureInside.set(failure);
                  });

      continuation.accept("result-1", upstream);

      assertSameSpan(outer, spanInside.get());
      assertEquals("after-stage", actionInside.get());
      assertEquals("result-1", resultInside.get());
      assertSame(upstream, failureInside.get());
      assertSame(outer, DLogContextHolder.get());
    }
    assertNothingLeftOpen();
  }

  private static void captureCurrent(
      AtomicReference<LogSpan> span, AtomicReference<String> action) {
    span.set(DLogContextHolder.get());
    action.set(MDC.get(DLogContextKeys.DLOG_ACTION));
  }

  private static void runOnAnotherThread(Runnable work) throws Exception {
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread thread =
        new Thread(
            () -> {
              try {
                work.run();
              } catch (Throwable t) {
                failure.set(t);
              }
            });
    thread.start();
    thread.join();
    assertNull(failure.get(), "failed on the other thread");
  }

  private static void assertSameSpan(LogSpan expected, LogSpan actual) {
    assertNotNull(actual, "a span must be current inside the work");
    assertEquals(expected.getTraceId(), actual.getTraceId());
    assertEquals(expected.getSpanId(), actual.getSpanId());
    assertEquals(expected.getParentSpanId(), actual.getParentSpanId());
  }

  private static void assertLoggedInSpan(
      ILoggingEvent event, LogSpan span, String action, Throwable failure) {
    assertEquals(span.getTraceId(), event.getMDCPropertyMap().get(DLogContextKeys.DLOG_TRACE_ID));
    assertEquals(span.getSpanId(), event.getMDCPropertyMap().get(DLogContextKeys.DLOG_SPAN_ID));
    assertEquals(action, event.getMDCPropertyMap().get(DLogContextKeys.DLOG_ACTION));
    assertEquals(failure.getClass().getName(), event.getThrowableProxy().getClassName());
    assertEquals(failure.getMessage(), event.getThrowableProxy().getMessage());
  }

  private static void assertNothingLeftOpen() {
    assertNull(DLogContextHolder.getIfPresent());
    assertNull(MDC.get(DLogContextKeys.DLOG_TRACE_ID));
    assertNull(MDC.get(DLogContextKeys.DLOG_SPAN_ID));
    assertNull(MDC.get(DLogContextKeys.DLOG_ACTION));
  }

  /** Starts collecting what {@link LogSpanRunnerImpl} logs by default; see {@link #watchLogsOf}. */
  private static List<ILoggingEvent> watchSpanFailures() {
    return watchLogsOf(LogSpanRunnerImpl.class);
  }

  /**
   * Starts collecting what the logger of the given class logs. Logback fills an event's MDC lazily,
   * on first read, so each event is prepared right when appended, while its span is still open.
   */
  private static List<ILoggingEvent> watchLogsOf(Class<?> loggedUnder) {
    Assumptions.assumeTrue(
        LoggerFactory.getILoggerFactory() instanceof LoggerContext,
        "Logback is not the SLF4J provider on this classpath");
    LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
    ListAppender<ILoggingEvent> appender =
        new ListAppender<>() {
          @Override
          protected void append(ILoggingEvent event) {
            event.prepareForDeferredProcessing();
            super.append(event);
          }
        };
    appender.start();
    loggerContext.getLogger(loggedUnder).addAppender(appender);
    return appender.list;
  }

  private static List<Level> levelsOf(List<ILoggingEvent> events) {
    return events.stream().map(ILoggingEvent::getLevel).collect(Collectors.toList());
  }

  private static List<String> actionsOf(List<ILoggingEvent> events) {
    return events.stream()
        .map(event -> event.getMDCPropertyMap().get(DLogContextKeys.DLOG_ACTION))
        .collect(Collectors.toList());
  }

  /** Stands in for the class in whose name an application wants its exceptions reported. */
  static class ReportsElsewhere {}
}
