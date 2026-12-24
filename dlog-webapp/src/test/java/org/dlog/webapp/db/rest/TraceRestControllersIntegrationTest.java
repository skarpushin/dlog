package org.dlog.webapp.db.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.dlog.webapp.LogsIndexTestContext;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Checks the read-only JSON APIs of a trace against the real row services: the spans of the trace
 * ordered by start time, and its exception instances newest first with the example of the message
 * chain of their exception hash. Every test starts from an empty logs index.
 */
@Testcontainers(disabledWithoutDocker = true)
class TraceRestControllersIntegrationTest {

  private static final long TIMESTAMP = 1704067200123L; // 2024-01-01T00:00:00.123 UTC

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
  void spansOfTheTraceAreReturnedOrderedByStartTime(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      SpanRowService spanRowService = ctx.getBean(SpanRowService.class);
      TraceSpansRestController controller = new TraceSpansRestController(spanRowService);
      spanRowService.create(span("child", "t1", "root", 3000));
      spanRowService.create(span("other", "t2", null, 500));
      spanRowService.create(span("early", "t1", "root", 1000));
      spanRowService.create(span("root", "t1", null, 2000));

      List<SpanRow> spans = controller.getTraceSpans("t1");

      assertEquals(List.of("early", "root", "child"), spans.stream().map(SpanRow::getId).toList());
      assertNull(spans.get(1).getParentSpanId());
      assertEquals("root", spans.get(2).getParentSpanId());
      assertEquals("child-action", spans.get(2).getAction());
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceWithoutRowsHasNoSpansAndNoExceptions(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      TraceSpansRestController spansController = spansController(ctx);
      TraceExceptionsRestController exceptionsController = exceptionsController(ctx);

      assertTrue(spansController.getTraceSpans("no-such-trace").isEmpty());
      assertTrue(exceptionsController.getTraceExceptions("no-such-trace", null).isEmpty());
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void blankTraceIdIsRejected(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      TraceSpansRestController spansController = spansController(ctx);
      TraceExceptionsRestController exceptionsController = exceptionsController(ctx);

      assertThrows(IllegalArgumentException.class, () -> spansController.getTraceSpans(" "));
      assertThrows(IllegalArgumentException.class, () -> spansController.getTraceSpans(null));
      assertThrows(
          IllegalArgumentException.class, () -> exceptionsController.getTraceExceptions(" ", null));
      assertThrows(
          IllegalArgumentException.class,
          () -> exceptionsController.getTraceExceptions(null, null));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void exceptionsOfTheTraceAreReturnedNewestFirstWithTheExampleOfTheirHash(
      String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      ExceptionHashRowService hashService = ctx.getBean(ExceptionHashRowService.class);
      ExceptionInstanceRowService instanceService = ctx.getBean(ExceptionInstanceRowService.class);
      TraceExceptionsRestController controller = exceptionsController(ctx);
      ExceptionHashRow first = hashService.create(hashRow("java.lang.RuntimeException: boom"));
      ExceptionHashRow second =
          hashService.create(hashRow("java.lang.IllegalStateException: gone"));
      instanceService.create(instance(first.getId(), TIMESTAMP, "t1"));
      instanceService.create(instance(second.getId(), TIMESTAMP + 5_000, "t1"));
      instanceService.create(instance(first.getId(), TIMESTAMP + 6_000, "t2"));

      List<TraceExceptionDto> ret = controller.getTraceExceptions("t1", "Europe/Berlin");

      assertEquals(2, ret.size(), "only the instances of the trace");
      assertEquals(second.getId(), ret.get(0).getExceptionId(), "newest first");
      assertEquals("2024-01-01 01:00:05.123", ret.get(0).getSeenAt());
      assertEquals("java.lang.IllegalStateException: gone", ret.get(0).getMessageChainExample());
      assertEquals(first.getId(), ret.get(1).getExceptionId());
      assertEquals("2024-01-01 01:00:00.123", ret.get(1).getSeenAt());
      assertEquals("java.lang.RuntimeException: boom", ret.get(1).getMessageChainExample());
      assertEquals("t1", ret.get(1).getTraceId());
      assertEquals("t1", ret.get(1).getSpanId());
      assertEquals("user.user@domain.com", ret.get(1).getUserId());
      assertEquals("it-service", ret.get(1).getServiceName());
      assertEquals("1.0", ret.get(1).getServiceVersion());
      assertEquals("do work", ret.get(1).getAction());
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void exceptionsAreRenderedInTheGivenTimezoneAndFallBackToUtc(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      ExceptionHashRowService hashService = ctx.getBean(ExceptionHashRowService.class);
      ExceptionInstanceRowService instanceService = ctx.getBean(ExceptionInstanceRowService.class);
      TraceExceptionsRestController controller = exceptionsController(ctx);
      ExceptionHashRow hash = hashService.create(hashRow("java.lang.RuntimeException: boom"));
      instanceService.create(instance(hash.getId(), TIMESTAMP, "t1"));

      assertEquals(
          "2024-01-01 00:00:00.123", controller.getTraceExceptions("t1", null).get(0).getSeenAt());
      assertEquals(
          "2024-01-01 00:00:00.123",
          controller.getTraceExceptions("t1", "not-a-zone").get(0).getSeenAt());
      assertEquals(
          "2024-01-01 01:00:00.123",
          controller.getTraceExceptions("t1", "Europe/Berlin").get(0).getSeenAt());
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void atMostTheHundredNewestExceptionsAreReturned(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      ExceptionHashRowService hashService = ctx.getBean(ExceptionHashRowService.class);
      ExceptionInstanceRowService instanceService = ctx.getBean(ExceptionInstanceRowService.class);
      TraceExceptionsRestController controller = exceptionsController(ctx);
      ExceptionHashRow hash = hashService.create(hashRow("java.lang.RuntimeException: boom"));
      for (int seconds = 0; seconds < 105; seconds++) {
        instanceService.create(instance(hash.getId(), TIMESTAMP + seconds * 1_000L, "t1"));
      }

      List<TraceExceptionDto> ret = controller.getTraceExceptions("t1", null);

      assertEquals(100, ret.size());
      assertEquals("2024-01-01 00:01:44.123", ret.get(0).getSeenAt(), "the newest one");
      assertEquals("2024-01-01 00:00:05.123", ret.get(99).getSeenAt(), "the oldest returned");
    }
  }

  /** Builds the application context of the given database on an empty logs index. */
  private AnnotationConfigApplicationContext emptyIndex(String profile) {
    AnnotationConfigApplicationContext ctx = logsIndex.buildContext(profile, basePath.toString());
    LogsIndexTestContext.deleteStoredRows(ctx);
    return ctx;
  }

  private static TraceSpansRestController spansController(AnnotationConfigApplicationContext ctx) {
    return new TraceSpansRestController(ctx.getBean(SpanRowService.class));
  }

  private static TraceExceptionsRestController exceptionsController(
      AnnotationConfigApplicationContext ctx) {
    return new TraceExceptionsRestController(
        ctx.getBean(ExceptionInstanceRowService.class), ctx.getBean(ExceptionHashRowService.class));
  }

  private static SpanRow span(String id, String traceId, String parentSpanId, long startedAt) {
    SpanRow ret = new SpanRow();
    ret.setId(id);
    ret.setTraceId(traceId);
    ret.setParentSpanId(parentSpanId);
    ret.setStartedAt(startedAt);
    ret.setFinishedAt(startedAt + 100);
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");
    ret.setAction(id.equals(traceId) ? "root-action" : "child-action");
    return ret;
  }

  private static ExceptionHashRow hashRow(String messageChainExample) {
    ExceptionHashRow ret = new ExceptionHashRow();
    ret.setExceptionHash("hash-of-" + messageChainExample);
    ret.setStackTraceExample("stack of " + messageChainExample);
    ret.setMessageChainExample(messageChainExample);
    ret.setLastSeenAt(TIMESTAMP);
    return ret;
  }

  private static ExceptionInstanceRow instance(long exceptionId, long seenAt, String traceId) {
    ExceptionInstanceRow ret = new ExceptionInstanceRow();
    ret.setExceptionId(exceptionId);
    ret.setSeenAt(seenAt);
    ret.setTraceId(traceId);
    ret.setSpanId(traceId);
    ret.setUserId("user.user@domain.com");
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");
    ret.setAction("do work");
    return ret;
  }
}
