package org.dlog.client.code;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import org.dlog.client.code.api.DLogContextKeys;
import org.dlog.client.code.api.LogSpan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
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

  /**
   * Starts collecting what {@link LogSpanRunnerImpl} logs. Logback fills an event's MDC lazily, on
   * first read, so each event is prepared right when appended, while its span is still open.
   */
  private static List<ILoggingEvent> watchSpanFailures() {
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
    loggerContext.getLogger(LogSpanRunnerImpl.class).addAppender(appender);
    return appender.list;
  }
}
