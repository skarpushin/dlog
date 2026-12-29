package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.stream.Stream;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.LogsIndexTestContext;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Checks on the real schema, for both supported databases, that the postponed refresh of a span row
 * is not lost when the cache of the persistence shard has forgotten the row. The cache keeps a row
 * for {@link LogsPersistServiceImpl#MAX_AGE} after it was put there, while the write of its refresh
 * is postponed for as long as the span keeps logging.
 */
@Testcontainers(disabledWithoutDocker = true)
class LogsPersistServiceImplPostponedRefreshIntegrationTest {

  /** Bounds the wait for the postponed refresh of a row to be written. */
  private static final Duration FLUSH_TIMEOUT = Duration.ofSeconds(10);

  private static final Instant EVENT_TIME = Instant.parse("2026-12-29T10:00:00Z");

  private static final String TRACE_ID = "t1";

  private static final String SPAN_ID = "s1";

  private static final int FIRST_EVENT_SECONDS = 1;

  private static final int EXCEPTION_EVENT_SECONDS = 2;

  private static final int LAST_EVENT_SECONDS = 8;

  private static final LogsIndexTestContext logsIndex = new LogsIndexTestContext();

  @TempDir Path basePath;

  @BeforeAll
  static void startDatabases() {
    logsIndex.start();
  }

  @AfterAll
  static void stopDatabases() {
    logsIndex.close();
  }

  static Stream<Arguments> databases() {
    return LogsIndexTestContext.databases();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void postponedRefreshIsNotLostWhenTheCacheForgetsTheRow(String db, String profile)
      throws InterruptedException {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      SpanRowService spanRowService = ctx.getBean(SpanRowService.class);

      // GIVEN a span whose second event carries an exception, and which then logs an event every
      // half second for longer than the cache keeps its row, so that the cache forgets the row
      // while the write of its refresh is still postponed
      persister.persist(event(FIRST_EVENT_SECONDS));
      Thread.sleep(500);
      persister.persist(exceptionEvent(EXCEPTION_EVENT_SECONDS));
      for (int seconds = EXCEPTION_EVENT_SECONDS + 1; seconds <= LAST_EVENT_SECONDS; seconds++) {
        Thread.sleep(500);
        persister.persist(event(seconds));
      }

      // WHEN the refresh of the row falls due after the last event and is written
      SpanRow row = awaitSpanRowEndingAt(spanRowService, timeOf(LAST_EVENT_SECONDS));

      // THEN the written row keeps the exception marker which the second event added
      assertTrue(row.isHasException(), "the row must keep the exception of the second event");
      assertEquals(timeOf(FIRST_EVENT_SECONDS), row.getStartedAt());
    }
  }

  /** Builds the application context of the given database on an empty logs index. */
  private AnnotationConfigApplicationContext emptyIndex(String profile) {
    AnnotationConfigApplicationContext ctx = logsIndex.buildContext(profile, basePath.toString());
    LogsIndexTestContext.deleteStoredRows(ctx);
    return ctx;
  }

  /** Returns the time of the event which is the given number of seconds after the fixed time. */
  private static long timeOf(int seconds) {
    return EVENT_TIME.plusSeconds(seconds).toEpochMilli();
  }

  /**
   * Returns an event of the trace and its span, the given number of seconds after the fixed time.
   */
  private static LogEventData event(int seconds) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(TRACE_ID);
    ret.setSpanId(SPAN_ID);
    ret.setTimeStamp(timeOf(seconds));
    ret.setMessage("event " + seconds);
    ret.setSeverity("INFO");
    ret.setThread("it-thread");
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");
    return ret;
  }

  /** Returns an event which, in addition to {@link #event(int)}, carries one exception. */
  private static LogEventData exceptionEvent(int seconds) {
    LogEventData ret = event(seconds);
    ret.setMessage("exception");
    ret.setSeverity("ERROR");
    StackTraceRow frame = new StackTraceRow();
    frame.setClassName("com.acme.Exploding");
    frame.setMethodName("explode");
    frame.setFileName("Exploding.java");
    frame.setLineNumber(42);
    ExceptionDescription exception = new ExceptionDescription();
    exception.setExceptionClass("java.lang.IllegalStateException");
    exception.setMessage("boom");
    exception.setStackTrace(new StackTraceRow[] {frame});
    ret.setExceptionsChain(new ExceptionDescription[] {exception});
    return ret;
  }

  /**
   * Waits until the row of the span ends with the given time, which is when its last postponed
   * refresh is written, and returns the row.
   */
  private static SpanRow awaitSpanRowEndingAt(SpanRowService spanRowService, long finishedAt)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + FLUSH_TIMEOUT.toMillis();
    for (SpanRow row = spanRowService.findById(SPAN_ID);
        row.getFinishedAt() != finishedAt && System.currentTimeMillis() < deadline;
        row = spanRowService.findById(SPAN_ID)) {
      Thread.sleep(25);
    }
    return spanRowService.findById(SPAN_ID);
  }
}
