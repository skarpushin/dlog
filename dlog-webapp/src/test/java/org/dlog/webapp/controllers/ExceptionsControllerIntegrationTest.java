package org.dlog.webapp.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.dlog.webapp.LogsIndexTestContext;
import org.dlog.webapp.MenuLinks;
import org.dlog.webapp.MvcActions;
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
 * Renders the exceptions pages against the real row services and the real templates. Every test
 * starts from an empty logs index and stores the rows it needs through the row services.
 */
@Testcontainers(disabledWithoutDocker = true)
class ExceptionsControllerIntegrationTest {

  private static final Duration DEFAULT_TIMEFRAME = Duration.ofMinutes(30);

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
  void exceptionPageLinksOccurrencesToTheirTracesAndSpansAndFallsBackToTheInstanceWhenItsSpanIsGone(
      String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      ExceptionHashRowService hashService = ctx.getBean(ExceptionHashRowService.class);
      ExceptionInstanceRowService instanceService = ctx.getBean(ExceptionInstanceRowService.class);
      SpanRowService spanService = ctx.getBean(SpanRowService.class);
      ExceptionHashRow hash = hashService.create(hashRow("links"));
      spanService.create(span("span-1", "trace-1"));
      instanceService.create(instance(hash.getId(), "trace-1", "span-1", "fallback-user"));
      // The span of this occurrence was cleaned up, so the page shows what the instance keeps
      instanceService.create(instance(hash.getId(), "trace-2", "purged", "retained-user"));

      MvcActions mvc = MvcActions.renderingPages(exceptionsController(ctx));
      String html = mvc.get("/exception/" + hash.getId()).body();

      assertEquals(200, mvc.status());
      assertTrue(html.contains("/trace/trace-1/raw"), html);
      assertTrue(html.contains("/trace/trace-1\""), html);
      assertTrue(html.contains("/span/span-1/raw"), html);
      assertTrue(html.contains("/span/span-1\""), html);
      assertTrue(html.contains("span-user"), html);
      assertTrue(html.contains("span-service"), html);
      assertTrue(html.contains("tenant-1"), html);
      assertTrue(html.contains("node-ip-1"), html);
      assertTrue(html.contains("node-1"), html);
      assertTrue(html.contains("10.0.0.1"), html);
      assertTrue(html.contains("1.2.3"), html);
      assertTrue(html.contains("retained-user"), html);
      assertTrue(html.contains("retained-service"), html);
      assertTrue(html.contains("retained-action"), html);
      assertTrue(html.contains("retained-version"), html);
      assertTrue(html.contains("User IP"), html);
      assertTrue(html.contains("Tenant ID"), html);
      assertTrue(html.contains("Node IP"), html);
      assertTrue(html.contains("Service Version"), html);
      assertFalse(html.contains("No exception instances found"), html);
      assertFalse(html.contains(">Exc</th>"), html);
      assertTrue(html.indexOf("Occurrences") < html.indexOf("Stack trace example"), html);
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void filteredStackTraceIsShownAndTheFullOneSitsBehindAToggle(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      ExceptionHashRow hash =
          ctx.getBean(ExceptionHashRowService.class).create(hashRow("filtered"));
      hash.setFilteredStackTraceExample("own-code-stack");
      ctx.getBean(ExceptionHashRowService.class).update(hash);

      MvcActions mvc = MvcActions.renderingPages(exceptionsController(ctx));
      String html = mvc.get("/exception/" + hash.getId()).body();

      assertEquals(200, mvc.status());
      assertFalse(tag(html, "filtered-stack-trace").contains("hidden"), "filtered must be visible");
      assertTrue(tag(html, "full-stack-trace").contains("hidden"), "full must be hidden");
      assertTrue(html.contains(">own-code-stack</div>"), html);
      assertTrue(html.contains(">exception-stack</div>"), html);

      // The toggle sits right after the title; its filter icon is "applied" (filled) and it is
      // pressed while the filtered trace is shown, and its label names the state shown
      assertTrue(
          Pattern.compile("<h3>Stack trace example</h3>\\s*<button[^>]*id=\"stack-trace-toggle\"")
              .matcher(html)
              .find(),
          html);
      String toggle = toggleButton(html);
      assertTrue(toggle.contains("class=\"stack-toggle is-filtered\""), toggle);
      assertTrue(toggle.contains("aria-pressed=\"true\""), toggle);
      assertTrue(toggle.contains("<path class=\"funnel\""), toggle);
      assertTrue(
          toggle.contains("<span class=\"stack-toggle-label\">Showing filtered results</span>"),
          toggle);
      assertTrue(toggle.contains("Click to show the full stack trace"), toggle);
      assertTrue(html.contains("'Showing filtered results' : 'Showing raw results'"), html);
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void fullStackTraceIsShownWithoutAToggleWhenThereIsNoFilteredOne(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      // Exceptions registered before own code packages existed have no filtered stack trace
      ExceptionHashRow hash =
          ctx.getBean(ExceptionHashRowService.class).create(hashRow("no-filter"));

      MvcActions mvc = MvcActions.renderingPages(exceptionsController(ctx));
      String html = mvc.get("/exception/" + hash.getId()).body();

      assertEquals(200, mvc.status());
      assertTrue(tag(html, "filtered-stack-trace").contains("hidden"), "filtered must be hidden");
      assertFalse(tag(html, "full-stack-trace").contains("hidden"), "full must be visible");
      assertFalse(html.contains("class=\"stack-toggle"), html);
      assertTrue(html.contains(">exception-stack</div>"), html);
      assertTrue(html.contains("No exception instances found"), html);
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void noToggleIsShownWhenTheFilteredStackTraceEqualsTheFullOne(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      // An exception that consists of own code frames only has nothing to filter out
      ExceptionHashRowService hashService = ctx.getBean(ExceptionHashRowService.class);
      ExceptionHashRow hash = hashService.create(hashRow("same"));
      hash.setFilteredStackTraceExample(hash.getStackTraceExample());
      hashService.update(hash);

      MvcActions mvc = MvcActions.renderingPages(exceptionsController(ctx));
      String html = mvc.get("/exception/" + hash.getId()).body();

      assertEquals(200, mvc.status());
      assertFalse(html.contains("class=\"stack-toggle"), html);
      assertFalse(tag(html, "filtered-stack-trace").contains("hidden"), "filtered must be visible");
      assertTrue(tag(html, "full-stack-trace").contains("hidden"), "full must be hidden");
      assertTrue(html.contains("<h3>Stack trace example</h3>"), html);
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void pagesOfferAUserWhoMayOnlyReadThePagesWhichReadAndNoConfigurationPage(
      String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      ExceptionHashRow hash = ctx.getBean(ExceptionHashRowService.class).create(hashRow("menu"));
      MvcActions mvc = MvcActions.renderingPages(exceptionsController(ctx));

      String exceptionsPage = mvc.pageOfUser("/exceptions", "DLOG_READ");
      String exceptionPage = mvc.pageOfUser("/exception/" + hash.getId(), "DLOG_READ");

      assertEquals(200, mvc.status());
      MenuLinks.assertMenuOfReader(exceptionsPage);
      MenuLinks.assertMenuOfReader(exceptionPage);
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void exceptionsPageSortsByOccurrenceCountInBothDirections(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      ExceptionHashRowService hashService = ctx.getBean(ExceptionHashRowService.class);
      ExceptionInstanceRowService instanceService = ctx.getBean(ExceptionInstanceRowService.class);
      storeExceptionWithOccurrences(hashService, instanceService, "lo", 3);
      storeExceptionWithOccurrences(hashService, instanceService, "hi", 8);
      MvcActions mvc = MvcActions.renderingPages(exceptionsController(ctx));

      String ascending = mvc.get("/exceptions", MvcActions.parameter("sort", "count_asc")).body();
      String descending = mvc.get("/exceptions", MvcActions.parameter("sort", "count_desc")).body();

      assertTrue(ascending.indexOf(">3</td>") < ascending.indexOf(">8</td>"), ascending);
      assertTrue(descending.indexOf(">8</td>") < descending.indexOf(">3</td>"), descending);
      assertTrue(ascending.contains("/exceptions?tf=30m&amp;sort=count_asc"), ascending);
      assertTrue(ascending.contains("href=\"/exceptions?tf=30m&amp;sort=count_desc\""), ascending);
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void exceptionsPageTrimsAffectedUsersAfterTenAndKeepsTheWholeListInTheTooltip(
      String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      ExceptionHashRowService hashService = ctx.getBean(ExceptionHashRowService.class);
      ExceptionInstanceRowService instanceService = ctx.getBean(ExceptionInstanceRowService.class);
      ExceptionHashRow hash = hashService.create(hashRow("users"));
      for (int userNo = 1; userNo <= 11; userNo++) {
        instanceService.create(
            instance(
                hash.getId(),
                "u-trace-%02d".formatted(userNo),
                "u-span-%02d".formatted(userNo),
                "user-%02d".formatted(userNo)));
      }
      MvcActions mvc = MvcActions.renderingPages(exceptionsController(ctx));

      String html = mvc.get("/exceptions").body();

      assertEquals(200, mvc.status());
      Matcher usersCell = Pattern.compile("<td title=\"([^\"]*)\">([^<]*)</td>").matcher(html);
      assertTrue(usersCell.find(), html);
      assertTrue(usersCell.group(1).contains("user-11"), html);
      assertEquals(
          "user-01, user-02, user-03, user-04, user-05, user-06, user-07, user-08, user-09, user-10, ...",
          usersCell.group(2));
    }
  }

  /** Builds the application context of the given database on an empty logs index. */
  private AnnotationConfigApplicationContext emptyIndex(String profile) {
    AnnotationConfigApplicationContext ctx = logsIndex.buildContext(profile, basePath.toString());
    LogsIndexTestContext.deleteStoredRows(ctx);
    return ctx;
  }

  private static ExceptionsController exceptionsController(AnnotationConfigApplicationContext ctx) {
    return new ExceptionsController(
        ctx.getBean(ExceptionHashRowService.class),
        ctx.getBean(ExceptionInstanceRowService.class),
        ctx.getBean(SpanRowService.class));
  }

  private static void storeExceptionWithOccurrences(
      ExceptionHashRowService hashService,
      ExceptionInstanceRowService instanceService,
      String code,
      int occurrences) {
    ExceptionHashRow hash = hashService.create(hashRow(code));
    for (int occurrence = 1; occurrence <= occurrences; occurrence++) {
      instanceService.create(
          instance(hash.getId(), code + "-trace", code + "-span-" + occurrence, code + "-user"));
    }
  }

  /** Stores an exception seen now, so that it belongs to the default timeframe of the pages. */
  private static ExceptionHashRow hashRow(String code) {
    ExceptionHashRow ret = new ExceptionHashRow();
    ret.setExceptionHash("hash-of-" + code);
    ret.setStackTraceExample("exception-stack");
    ret.setMessageChainExample("exception-message");
    ret.setLastSeenAt(System.currentTimeMillis());
    return ret;
  }

  private static ExceptionInstanceRow instance(
      long exceptionId, String traceId, String spanId, String userId) {
    ExceptionInstanceRow ret = new ExceptionInstanceRow();
    ret.setExceptionId(exceptionId);
    ret.setSeenAt(System.currentTimeMillis() - DEFAULT_TIMEFRAME.toMillis() / 2);
    ret.setTraceId(traceId);
    ret.setSpanId(spanId);
    ret.setUserId(userId);
    ret.setServiceName("retained-service");
    ret.setServiceVersion("retained-version");
    ret.setAction("retained-action");
    return ret;
  }

  private static SpanRow span(String id, String traceId) {
    SpanRow ret = new SpanRow();
    ret.setId(id);
    ret.setTraceId(traceId);
    ret.setStartedAt(System.currentTimeMillis());
    ret.setFinishedAt(System.currentTimeMillis());
    ret.setUserId("span-user");
    ret.setServiceName("span-service");
    ret.setServiceVersion("1.2.3");
    ret.setAction("span-action");
    ret.setIp("10.0.0.1");
    ret.setTenantId("tenant-1");
    ret.setNodeIp("node-ip-1");
    ret.setNodeName("node-1");
    return ret;
  }

  /** Returns the opening tag of the stack trace {@code <div>} with the given id. */
  private static String tag(String html, String id) {
    Matcher tag = Pattern.compile("<div class=\"mono\" id=\"" + id + "\"[^>]*>").matcher(html);
    assertTrue(tag.find(), "no <div> with id " + id);
    return tag.group();
  }

  /** Returns the whole stack trace toggle {@code <button>} element. */
  private static String toggleButton(String html) {
    Matcher button =
        Pattern.compile("<button[^>]*id=\"stack-trace-toggle\"[^>]*>.*?</button>", Pattern.DOTALL)
            .matcher(html);
    assertTrue(button.find(), "no stack trace toggle button");
    return button.group();
  }
}
