package org.dlog.webapp.live_updates;

import static org.dlog.webapp.MvcActions.cookie;
import static org.dlog.webapp.MvcActions.header;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.Gson;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.dlog.shared.Actions;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.LogsIndexTestContext;
import org.dlog.webapp.MvcActions;
import org.dlog.webapp.config.DataAccessConfig;
import org.dlog.webapp.config.EasyCrudConfigMariaDB;
import org.dlog.webapp.config.EasyCrudConfigPostgres;
import org.dlog.webapp.config.LogsPersistConfig;
import org.dlog.webapp.config.TracesIndexConfig;
import org.dlog.webapp.controllers.IndexController;
import org.dlog.webapp.controllers.TraceController;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.live_updates.impl.LiveUpdatesRegistryImpl;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.TraceEventsEnricher;
import org.dlog.webapp.traces.RawTraceRenderer;
import org.dlog.webapp.traces_index.IndexFragmentsRenderer;
import org.dlog.webapp.traces_index.LogSearchCompletionDto;
import org.dlog.webapp.traces_index.LogSearchProgressRegistry;
import org.dlog.webapp.traces_index.LogSearchProgressRestController;
import org.dlog.webapp.traces_index.TracesIndexService;
import org.dlog.webapp.utils.TraceIdShards;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

/**
 * Checks the streams of live updates of the WebUI against the real persister, the real row services
 * and the real templates, on each of the two supported databases.
 *
 * <p>The stream of a traces index page: the page offers its switch on the first page only, the
 * stream brings the table up to date when it opens, and every trace which the persister stores and
 * which the filters select arrives on top of the table.
 *
 * <p>The stream of a trace page or span page: the page offers its switch, the stream brings the
 * page up to date with the events stored behind the ones it holds, and every event and span which
 * the trace stores afterwards reaches the page, the spans marked of which the page shows the
 * events.
 *
 * <p>The class is skipped automatically when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class LiveUpdatesRestControllerIntegrationTest {

  private static final String DB_PASSWORD = "dlog-it-password";

  /**
   * Holds how long a test waits for an update which needs no postponed write of a span row: a few
   * batch intervals of the registry.
   */
  private static final Duration UPDATE_TIMEOUT = Duration.ofSeconds(5);

  /**
   * Holds how long a test waits for an update which needs the postponed write of a changed span
   * row: the persister writes it two seconds after the last event of the span at the earliest, and
   * one minute after its first change at the latest.
   */
  private static final Duration POSTPONED_WRITE_TIMEOUT = Duration.ofSeconds(10);

  /**
   * Holds how long a test waits before it asserts that the stream stayed silent: longer than a few
   * batch intervals.
   */
  private static final Duration SILENCE = Duration.ofMillis(1500);

  /** Holds the id under which a test page watches a log-contents search. */
  private static final String SEARCH_ID = "0123456789abcdef0123456789abcdef";

  /** Holds the name of the events of the stream of a trace page. */
  private static final String CHANGES_EVENT = "changes";

  /** Matches the switch of the live updates while the page renders it disabled. */
  private static final Pattern DISABLED_SWITCH =
      Pattern.compile("id=\"live-updates-toggle\"[^>]*\\sdisabled[\\s=>]");

  /** Reads the payloads of the stream of a trace page, which the web layer writes as JSON. */
  private static final ObjectMapper JSON = new ObjectMapper();

  @Container
  private static final PostgreSQLContainer<?> POSTGRES =
      new PostgreSQLContainer<>(DockerImageName.parse("postgres:17.4-alpine"))
          .withDatabaseName("dlog")
          .withUsername("dlog")
          .withPassword(DB_PASSWORD);

  @Container
  private static final MariaDBContainer<?> MARIADB =
      new MariaDBContainer<>(DockerImageName.parse("mariadb:11.4.5"))
          .withDatabaseName("dlog")
          .withUsername("dlog")
          .withPassword(DB_PASSWORD);

  @TempDir Path basePath;

  private final Gson gson = new Gson();

  static Stream<Arguments> databases() {
    return LogsIndexTestContext.databases();
  }

  /**
   * The first page offers the switch of the live updates, and the address of its stream carries the
   * filters of the page. A page behind the first one, and a page whose log-contents search still
   * runs, offer no switch; the lines which end the search carry it.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void pageOffersTheSwitchOnItsFirstPageOnly(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsIndexTestContext.deleteStoredRows(ctx);
      MvcActions mvc = MvcActions.renderingPages(ctx.getBean(IndexController.class));

      // WHEN: the first page is requested with filters
      mvc.get("/?service=svc&only-exceptions=true");

      // THEN: it carries the switch, and the address of its stream carries the filters
      String page = mvc.body();
      assertTrue(page.contains("id=\"live-updates-toggle\""), page);
      assertTrue(
          page.contains(
              "data-live-url=\"/api/traces-index/live-updates?service=svc&amp;only-exceptions=true\""),
          page);
      assertTrue(page.contains("Live updates off"), page);
      assertTrue(page.contains("id=\"index-summary-content\""), page);
      assertTrue(page.contains("id=\"index-footer\""), page);

      // AND: a page behind the first one offers no switch
      mvc.get("/?older-than=1&older-span=abc");
      assertEquals(200, mvc.status(), "the page behind the first one");
      assertFalse(mvc.body().contains("id=\"live-updates-toggle\""), mvc.body());

      // AND: a page which watches a log-contents search offers none while the search runs
      MvcActions searchMvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LogSearchProgressRestController.class));
      MvcActions.EventStream search =
          searchMvc.openEventStream(
              "/api/log-searches/" + SEARCH_ID + "/progress?log-contains=needle-nobody-wrote");
      awaitEnded(search, UPDATE_TIMEOUT);
      mvc.get("/?log-contains=needle-nobody-wrote&search-id=" + SEARCH_ID);
      assertEquals(200, mvc.status(), "the page which watches the search");
      assertFalse(mvc.body().contains("id=\"live-updates-toggle\""), mvc.body());

      // ... and the lines which end the search carry it, in the address of its stream
      LogSearchCompletionDto completion =
          gson.fromJson(awaitEvent(search, "finished"), LogSearchCompletionDto.class);
      assertTrue(
          completion.getSummaryHtml().contains("live-updates-toggle"), completion.getSummaryHtml());
      assertTrue(
          completion.getSummaryHtml().contains("live-updates?log-contains=needle-nobody-wrote"),
          completion.getSummaryHtml());
    }
  }

  /**
   * The first event of the stream carries the page as the server renders it when the stream opens:
   * the rows of the table newest first, and the lines above and below the table.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void streamFirstBringsTheTableUpToDate(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: two traces stored before the page opened its stream
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persister.persist(event("su1", "su1", "older action", "older message"));
      persister.persist(event("su2", "su2", "newer action", "newer message"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));

      // WHEN: the page opens the stream
      MvcActions.EventStream stream = mvc.openEventStream("/api/traces-index/live-updates");

      // THEN: its first event brings the whole table, newest first, and the lines around it
      IndexLiveSyncDto sync = gson.fromJson(awaitEvent(stream, "sync"), IndexLiveSyncDto.class);
      assertEquals(List.of("su2", "su1"), spanIdsOf(sync.getRowsHtml()));
      assertTrue(sync.getRowsHtml().get(0).contains("newer action"), sync.getRowsHtml().get(0));
      assertTrue(sync.getRowsHtml().get(1).contains("/trace/su1"), sync.getRowsHtml().get(1));
      assertTrue(
          sync.getSummaryHtml().contains("id=\"index-summary-content\""), sync.getSummaryHtml());
      assertTrue(
          sync.getSummaryHtml().contains("Currently showing 2 traces"), sync.getSummaryHtml());
      assertTrue(sync.getFooterHtml().contains("id=\"index-footer\""), sync.getFooterHtml());
      assertEquals("no", stream.header("X-Accel-Buffering"), "a proxy must not buffer the stream");
      assertTrue(stream.header("Content-Type").startsWith("text/event-stream"));
    }
  }

  /**
   * A new trace goes on top of the table. When the table is full, its bottom row makes room for it,
   * and the link to the next page continues behind the row which is now at the bottom.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void newTraceGoesOnTopAndAFullTableLosesItsBottomRow(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a page of three rows, filled with three traces, watching for live updates
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persister.persist(event("nt1", "nt1", "first action", "first message"));
      persister.persist(event("nt2", "nt2", "second action", "second message"));
      persister.persist(event("nt3", "nt3", "third action", "third message"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream =
          mvc.openEventStream(
              "/api/traces-index/live-updates", cookie(new Cookie("page-size", "3")));
      IndexLiveSyncDto sync = gson.fromJson(awaitEvent(stream, "sync"), IndexLiveSyncDto.class);
      assertEquals(List.of("nt3", "nt2", "nt1"), spanIdsOf(sync.getRowsHtml()));

      // WHEN: a new trace arrives
      persister.persist(event("nt4", "nt4", "fourth action", "fourth message"));

      // THEN: it goes on top of the table, and the bottom row makes room for it
      IndexLiveRowsDto update = gson.fromJson(awaitEvent(stream, "rows"), IndexLiveRowsDto.class);
      assertEquals(List.of("nt4"), spanIdsOf(update.getInsertedRowsHtml()));
      assertEquals(List.of(), update.getRemovedSpanIds());
      assertEquals(1, update.getRemovedBottomRows());
      // ... and the lines of the page describe the table as it is now
      assertTrue(
          update.getSummaryHtml().contains("Currently showing 3 traces"), update.getSummaryHtml());
      assertTrue(update.getFooterHtml().contains("older-span=nt2"), update.getFooterHtml());
      assertFalse(update.getFooterHtml().contains("older-span=nt3"), update.getFooterHtml());
    }
  }

  /**
   * Traces which arrive within one batch interval reach the page in one update, newest first, and a
   * table which is not full takes them all without losing a row.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void tracesOfOneBurstArriveInOneUpdate(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: an empty table of five rows, watching for live updates
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream =
          mvc.openEventStream(
              "/api/traces-index/live-updates", cookie(new Cookie("page-size", "5")));
      IndexLiveSyncDto sync = gson.fromJson(awaitEvent(stream, "sync"), IndexLiveSyncDto.class);
      assertTrue(sync.getRowsHtml().isEmpty(), sync.getRowsHtml().toString());
      assertTrue(
          sync.getSummaryHtml().contains("No traces match the current filters"),
          sync.getSummaryHtml());

      // WHEN: four traces arrive at once
      List<LogEventData> burst = new ArrayList<>();
      for (int i = 1; i <= 4; i++) {
        burst.add(event("bu" + i, "bu" + i, "burst action", "burst message " + i));
      }
      persister.persistAll(burst);

      // THEN: one update carries all of them, newest first, and the table loses nothing
      IndexLiveRowsDto update = gson.fromJson(awaitEvent(stream, "rows"), IndexLiveRowsDto.class);
      assertEquals(List.of("bu4", "bu3", "bu2", "bu1"), spanIdsOf(update.getInsertedRowsHtml()));
      assertEquals(List.of(), update.getRemovedSpanIds());
      assertEquals(0, update.getRemovedBottomRows());
      assertTrue(
          update.getSummaryHtml().contains("Currently showing 4 traces"), update.getSummaryHtml());
      // ... and no second update follows for the same burst
      Thread.sleep(SILENCE.toMillis());
      assertEquals(1, occurrences(stream.events(), "event:rows"), stream.events());
    }
  }

  /**
   * A trace which does not fit the filters of the page never reaches it, and one which fits does.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void tracesWhichDoNotFitTheFiltersAreNotSent(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a page which lists one service only
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream =
          mvc.openEventStream("/api/traces-index/live-updates?service=it-service");
      awaitEvent(stream, "sync");

      // WHEN: a trace of another service arrives
      LogEventData foreignTrace = event("ff1", "ff1", "foreign action", "foreign message");
      foreignTrace.setServiceName("another-service");
      persister.persist(foreignTrace);

      // THEN: it does not reach the page
      Thread.sleep(SILENCE.toMillis());
      assertEquals(0, occurrences(stream.events(), "event:rows"), stream.events());

      // WHEN: a trace of the listed service arrives
      persister.persist(event("ff2", "ff2", "listed action", "listed message"));

      // THEN: it does
      IndexLiveRowsDto update = gson.fromJson(awaitEvent(stream, "rows"), IndexLiveRowsDto.class);
      assertEquals(List.of("ff2"), spanIdsOf(update.getInsertedRowsHtml()));
    }
  }

  /**
   * A trace which starts without an exception is not selected by the "exceptions only" filter. An
   * exception event of the same span turns its row into one which the filter selects, and the trace
   * arrives when the persister writes the changed row.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceWithItsFirstExceptionFitsTheExceptionsOnlyFilterOnceItsRowIsWritten(
      String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a page which lists traces with exceptions only
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream =
          mvc.openEventStream("/api/traces-index/live-updates?only-exceptions=true");
      awaitEvent(stream, "sync");

      // WHEN: a trace without an exception arrives
      persister.persist(event("ex1", "ex1", "plain action", "no exception yet"));

      // THEN: it does not reach the page
      Thread.sleep(SILENCE.toMillis());
      assertEquals(0, occurrences(stream.events(), "event:rows"), stream.events());

      // WHEN: the same span logs an exception
      persister.persist(exceptionEvent("ex1", "ex1", "boom"));

      // THEN: the trace arrives, on top of the empty table, with its exception shown
      IndexLiveRowsDto update =
          gson.fromJson(
              awaitEvent(stream, "rows", POSTPONED_WRITE_TIMEOUT), IndexLiveRowsDto.class);
      assertEquals(List.of("ex1"), spanIdsOf(update.getInsertedRowsHtml()));
      assertEquals(0, update.getRemovedBottomRows());
      assertTrue(
          update.getInsertedRowsHtml().get(0).contains(">Yes<"),
          update.getInsertedRowsHtml().get(0));
      assertTrue(
          update.getSummaryHtml().contains("Currently showing 1 traces"), update.getSummaryHtml());
    }
  }

  /**
   * A shown trace whose row changes, here because a later event moves its finish time beyond the
   * newest trace shown, arrives again with its changed row and moves to the top of the table; the
   * table keeps its size.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void changedRowOfAShownTraceMovesItToTheTop(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a table which shows two traces, the older one below
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persister.persist(event("mv1", "mv1", "older action", "older message"));
      persister.persist(event("mv2", "mv2", "newer action", "newer message"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream = mvc.openEventStream("/api/traces-index/live-updates");
      IndexLiveSyncDto sync = gson.fromJson(awaitEvent(stream, "sync"), IndexLiveSyncDto.class);
      assertEquals(List.of("mv2", "mv1"), spanIdsOf(sync.getRowsHtml()));

      // WHEN: the older trace logs an event which is newer than everything shown
      persister.persist(event("mv1", "mv1", "older action", "still going"));

      // THEN: its row arrives again, and nothing else changes
      IndexLiveRowsDto update =
          gson.fromJson(
              awaitEvent(stream, "rows", POSTPONED_WRITE_TIMEOUT), IndexLiveRowsDto.class);
      assertEquals(List.of("mv1"), spanIdsOf(update.getInsertedRowsHtml()));
      assertEquals(List.of(), update.getRemovedSpanIds());
      assertEquals(0, update.getRemovedBottomRows());
      assertTrue(
          update.getSummaryHtml().contains("Currently showing 2 traces"), update.getSummaryHtml());
    }
  }

  /**
   * A shown trace whose row fits the filters no longer leaves the table once the persister writes
   * the row: an event without a trace id turns its span into one which the page hides by default.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceWhichFitsTheFiltersNoLongerLeavesTheTable(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a table which shows one trace
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persister.persist(event("lv1", "lv1", "shown action", "shown message"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream = mvc.openEventStream("/api/traces-index/live-updates");
      IndexLiveSyncDto sync = gson.fromJson(awaitEvent(stream, "sync"), IndexLiveSyncDto.class);
      assertEquals(List.of("lv1"), spanIdsOf(sync.getRowsHtml()));

      // WHEN: the span receives an event which carries no trace id
      persister.persist(event("lv1", "lv1", Actions.NO_TRACE_ID_PREFIX + " worker", "orphan"));

      // THEN: the row leaves the table, and the lines above it say that nothing is shown
      IndexLiveRowsDto update =
          gson.fromJson(
              awaitEvent(stream, "rows", POSTPONED_WRITE_TIMEOUT), IndexLiveRowsDto.class);
      assertEquals(List.of(), update.getInsertedRowsHtml());
      assertEquals(List.of("lv1"), update.getRemovedSpanIds());
      assertEquals(0, update.getRemovedBottomRows());
      assertTrue(
          update.getSummaryHtml().contains("No traces match the current filters"),
          update.getSummaryHtml());
    }
  }

  /**
   * A page which searches the log contents shows a new trace when an event of the trace contains
   * the text, and not when none does.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void logContentsPageShowsTheTracesWhoseLogsContainTheText(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a page which lists the traces whose logs contain a text, and one trace which does
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      String needle = "needle-live-updates";
      persister.persist(event("lc1", "lc1", "first action", "the " + needle + " is here"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream =
          mvc.openEventStream("/api/traces-index/live-updates?log-contains=" + needle);
      IndexLiveSyncDto sync = gson.fromJson(awaitEvent(stream, "sync"), IndexLiveSyncDto.class);
      assertEquals(List.of("lc1"), spanIdsOf(sync.getRowsHtml()));

      // WHEN: a trace without the text arrives
      persister.persist(event("lc2", "lc2", "quiet action", "nothing to see"));

      // THEN: it does not reach the page
      Thread.sleep(SILENCE.toMillis());
      assertEquals(0, occurrences(stream.events(), "event:rows"), stream.events());

      // WHEN: a trace whose event carries the text arrives
      persister.persist(event("lc3", "lc3", "loud action", "another " + needle));

      // THEN: it does
      IndexLiveRowsDto update = gson.fromJson(awaitEvent(stream, "rows"), IndexLiveRowsDto.class);
      assertEquals(List.of("lc3"), spanIdsOf(update.getInsertedRowsHtml()));
    }
  }

  /**
   * A trace whose logs contained the text before the page watched arrives when an event which does
   * not contain the text changes its row so that the other filters select it: the page reads the
   * lines which were stored before.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void logContentsPageSearchesTheLinesStoredBeforeItWatched(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a trace whose log contains the text but which has no exception yet, and a page
      // which lists the traces with exceptions whose logs contain the text
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      String needle = "needle-stored-earlier";
      persister.persist(event("ls1", "ls1", "early action", "the " + needle + " was logged"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream =
          mvc.openEventStream(
              "/api/traces-index/live-updates?log-contains=" + needle + "&only-exceptions=true");
      IndexLiveSyncDto sync = gson.fromJson(awaitEvent(stream, "sync"), IndexLiveSyncDto.class);
      assertTrue(sync.getRowsHtml().isEmpty(), sync.getRowsHtml().toString());

      // WHEN: the span logs an exception whose message does not contain the text
      persister.persist(exceptionEvent("ls1", "ls1", "boom"));

      // THEN: the trace arrives, because its earlier line contains the text
      IndexLiveRowsDto update =
          gson.fromJson(
              awaitEvent(stream, "rows", POSTPONED_WRITE_TIMEOUT), IndexLiveRowsDto.class);
      assertEquals(List.of("ls1"), spanIdsOf(update.getInsertedRowsHtml()));
    }
  }

  /**
   * A page which went away is forgotten: nothing the persister stores afterwards is collected for
   * it, so no update is scheduled for it anymore.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void pageWhichWentAwayIsForgotten(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a page watching for live updates
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream = mvc.openEventStream("/api/traces-index/live-updates");
      awaitEvent(stream, "sync");
      CountingUpdatesExecutor executor = ctx.getBean(CountingUpdatesExecutor.class);

      // WHEN: the browser goes away, and a trace arrives afterwards
      stream.browserGoesAway();
      awaitEnded(stream, UPDATE_TIMEOUT);
      int updatesScheduledBefore = executor.scheduledUpdates.get();
      persister.persist(event("fg1", "fg1", "unwatched action", "unwatched message"));

      // THEN: no update is scheduled for the page anymore, and its stream carries nothing
      Thread.sleep(SILENCE.toMillis());
      assertEquals(
          updatesScheduledBefore,
          executor.scheduledUpdates.get(),
          "no update may be scheduled for a forgotten page");
      assertFalse(stream.events().contains("event:rows"), stream.events());
    }
  }

  /**
   * More changes than a page collects between two updates end its stream instead of an update: the
   * browser connects again, and the new stream brings the page up to date.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void tooManyPendingChangesEndTheStream(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: an empty page watching for live updates
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream = mvc.openEventStream("/api/traces-index/live-updates");
      awaitEvent(stream, "sync");

      // WHEN: more span rows than a page collects are written at once, which is one batch of one
      // shard of the persister: every event below maps to the first shard
      int shards = ctx.getEnvironment().getProperty("logs-persist.shards", Integer.class);
      List<LogEventData> flood = new ArrayList<>();
      for (int i = 0; flood.size() <= LiveUpdatesRegistryImpl.MAX_PENDING_CHANGES; i++) {
        String id = "fl" + i;
        if (TraceIdShards.shardFor(id, shards) == 0) {
          flood.add(event(id, id, "flood action", "flood message"));
        }
      }
      persister.persistAll(flood);

      // THEN: the stream ends without an update
      awaitEnded(stream, UPDATE_TIMEOUT);
      assertFalse(stream.events().contains("event:rows"), stream.events());
    }
  }

  /**
   * The page of a trace and the page of a span offer the switch of the live updates, disabled until
   * the events are loaded, and the address of its stream continues behind the events the page
   * holds. The page of a span names the span and whether it includes the spans nested in it; a page
   * which could not identify its trace offers no switch.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void tracePageOffersTheSwitchAndItsAddressContinuesBehindTheEventsItHolds(
      String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a trace of a root span and a span nested in it
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persister.persist(event("tp1", "tp1", "root action", "root message"));
      persister.persist(childEvent("tp1", "tp1-child", "tp1", "child action", "child message"));
      MvcActions mvc = MvcActions.renderingPages(ctx.getBean(TraceController.class));

      // WHEN: the page of the trace is requested
      mvc.get("/trace/tp1");

      // THEN: it carries the switch, disabled until the events of the trace are loaded, and the
      // address of its stream continues behind the events the page holds
      String page = mvc.body();
      assertEquals(200, mvc.status(), page);
      assertTrue(page.contains("id=\"live-updates-toggle\""), page);
      assertTrue(DISABLED_SWITCH.matcher(page).find(), page);
      assertTrue(page.contains("data-live-url=\"/api/traces/tp1/live-updates?after=\""), page);
      assertTrue(page.contains("Live updates off"), page);

      // AND: the page of a span names the span and whether it includes the spans nested in it
      mvc.get("/span/tp1-child?recursive=true");
      assertTrue(
          mvc.body()
              .contains(
                  "data-live-url=\"/api/traces/tp1/live-updates?span=tp1-child&amp;recursive=true&amp;after=\""),
          mvc.body());
      mvc.get("/span/tp1-child");
      assertTrue(
          mvc.body()
              .contains(
                  "data-live-url=\"/api/traces/tp1/live-updates?span=tp1-child&amp;recursive=false&amp;after=\""),
          mvc.body());

      // AND: a page which could not identify its trace offers no switch
      mvc.get("/span/span-nobody-stored");
      assertEquals(200, mvc.status(), mvc.body());
      assertFalse(mvc.body().contains("id=\"live-updates-toggle\""), mvc.body());
    }
  }

  /**
   * The first event of the stream of a trace page brings the page up to date: the events which were
   * stored after the ones the page holds, and every span of the trace with whether the page shows
   * its events. Its id counts the events of the trace which went out.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceStreamFirstBringsThePageUpToDate(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a trace of two events, stored before the page opened its stream, which holds the
      // first one
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persister.persist(event("tu1", "tu1", "root action", "first message"));
      persister.persist(event("tu1", "tu1", "root action", "second message"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));

      // WHEN: the page opens its stream behind the event it holds
      MvcActions.EventStream stream = mvc.openEventStream("/api/traces/tu1/live-updates?after=1");

      // THEN: its first event carries the event stored after it, and the span of the trace, of
      // which the page shows the events
      StreamEvent first = awaitChanges(stream);
      JsonNode changes = json(first);
      assertEquals(List.of("second message"), messagesOf(changes));
      assertEquals(
          "tu1", changes.get("events").get(0).get("event").get("spanId").asText(), first.data);
      assertEquals(List.of("tu1"), spanIdsOf(changes));
      assertEquals(List.of("tu1"), selectedSpanIdsOf(changes));
      assertTrue(changes.get("exceptionIdsBySpanId").isEmpty(), changes.toString());
      // ... and its id counts the events of the trace which went out
      assertEquals("2", first.id);
      assertEquals("no", stream.header("X-Accel-Buffering"), "a proxy must not buffer the stream");
      assertTrue(stream.header("Content-Type").startsWith("text/event-stream"));
    }
  }

  /**
   * A span nested in a span of the trace and an event which the trace stores afterwards reach the
   * page: the events in the order they were stored, and the new span with its header, of which the
   * page shows the events.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceStreamSendsTheEventsAndSpansWhichArrive(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a trace of one event, watching for live updates behind it
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persister.persist(event("tn1", "tn1", "root action", "root message"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream = mvc.openEventStream("/api/traces/tn1/live-updates?after=1");
      awaitChanges(stream);

      // WHEN: a span nested in the root span starts, and the root span logs on
      persister.persist(childEvent("tn1", "tn1-nested", "tn1", "nested action", "nested message"));
      persister.persist(event("tn1", "tn1", "root action", "root goes on"));

      // THEN: both events arrive, in the order they were stored
      List<StreamEvent> updates = awaitChangesCarrying(stream, 2, UPDATE_TIMEOUT);
      assertEquals(List.of("nested message", "root goes on"), messagesOf(updates));
      // ... and the nested span arrives with its header, of which the page shows the events
      JsonNode nested = spanMentioned(updates, "tn1-nested");
      assertEquals("tn1", nested.get("span").get("parentSpanId").asText(), nested.toString());
      assertTrue(nested.get("selected").asBoolean(), nested.toString());
      // ... and the id of the last update counts the events of the trace which went out, while the
      // updates behind the first one carry no exceptions of the spans: each event names its own
      assertEquals("3", updates.get(updates.size() - 1).id);
      assertTrue(
          updates.stream().allMatch(update -> json(update).get("exceptionIdsBySpanId").isEmpty()),
          updates.toString());
    }
  }

  /**
   * An event which carries an exception arrives the way the events endpoint serves it, with the
   * title and the stack trace of its exception, and with the id of the row of its exception hash,
   * for the link to the details of the exception.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceStreamSendsAnExceptionEventTheWayTheEventsEndpointServesIt(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a trace of one event, watching for live updates behind it
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persister.persist(event("tx1", "tx1", "root action", "it begins"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream = mvc.openEventStream("/api/traces/tx1/live-updates?after=1");
      awaitChanges(stream);

      // WHEN: the span logs an exception
      persister.persist(exceptionEventWithFrames("tx1", "tx1", "boom"));

      // THEN: it arrives the way the events endpoint serves it
      JsonNode exceptionEvent = json(awaitChanges(stream, 2, UPDATE_TIMEOUT)).get("events").get(0);
      JsonNode exception = exceptionEvent.get("event").get("exceptionsChain").get(0);
      assertEquals("java.lang.RuntimeException: boom", exception.get("title").asText());
      assertTrue(
          exception.get("stackTraceText").asText().contains("com.acme.Foo.bar(Foo.java:10)"),
          exception.toString());
      // ... and with the id of the row of its exception hash
      long expectedExceptionId =
          ctx.getBean(ExceptionInstanceRowService.class)
              .findNewestExceptionIdsBySpanId("tx1")
              .get("tx1");
      assertEquals(expectedExceptionId, exceptionEvent.get("exceptionId").asLong());
    }
  }

  /**
   * The page of a span shows the events of that span only, or of the spans nested in it as well
   * when its address says so: the stream marks the spans of the page accordingly, the ones the page
   * knows already and the ones which arrive.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void spanPageSelectsTheSpansItsAddressNames(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a trace of a root span with two nested spans, one of which has a nested span of its
      // own, and the page of that first nested span, which includes the spans nested in it
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persister.persist(event("ts1", "ts1", "root action", "root message"));
      persister.persist(childEvent("ts1", "ts1-a", "ts1", "first nested action", "a"));
      persister.persist(childEvent("ts1", "ts1-b", "ts1", "second nested action", "b"));
      persister.persist(childEvent("ts1", "ts1-a-1", "ts1-a", "deep action", "a-1"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream =
          mvc.openEventStream("/api/traces/ts1/live-updates?span=ts1-a&recursive=true&after=4");

      // THEN: the first event carries every span, and selects the span of the page and the one
      // nested in it
      JsonNode first = json(awaitChanges(stream));
      assertEquals(List.of("ts1", "ts1-a", "ts1-b", "ts1-a-1"), spanIdsOf(first));
      assertEquals(List.of("ts1-a", "ts1-a-1"), selectedSpanIdsOf(first));
      assertTrue(first.get("events").isEmpty(), first.toString());

      // WHEN: a span nested in the span of the page starts, and a span nested next to it
      persister.persist(childEvent("ts1", "ts1-a-2", "ts1-a", "deep action", "a-2"));
      persister.persist(childEvent("ts1", "ts1-c", "ts1", "third nested action", "c"));

      // THEN: the first of them is selected, and the second one is not
      List<StreamEvent> updates = awaitChangesCarrying(stream, 2, UPDATE_TIMEOUT);
      assertTrue(spanMentioned(updates, "ts1-a-2").get("selected").asBoolean());
      assertFalse(spanMentioned(updates, "ts1-c").get("selected").asBoolean());

      // AND: the page of the span without the spans nested in it selects the span of the page only
      MvcActions.EventStream flat =
          mvc.openEventStream("/api/traces/ts1/live-updates?span=ts1-a&after=6");
      JsonNode flatFirst = json(awaitChanges(flat));
      assertEquals(List.of("ts1-a"), selectedSpanIdsOf(flatFirst));
      assertTrue(flatFirst.get("events").isEmpty(), flatFirst.toString());
    }
  }

  /**
   * An event of another trace never reaches the page, and one of the trace the page is about does.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceStreamIgnoresTheEventsOfOtherTraces(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a page about one trace, watching for live updates behind its only event
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persister.persist(event("to1", "to1", "watched action", "watched message"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream = mvc.openEventStream("/api/traces/to1/live-updates?after=1");
      awaitChanges(stream);

      // WHEN: another trace logs on
      persister.persist(event("other-trc", "other-sp", "other action", "other message"));

      // THEN: it does not reach the page
      Thread.sleep(SILENCE.toMillis());
      assertEquals(1, completeEvents(stream.events(), CHANGES_EVENT).size(), stream.events());

      // WHEN: the trace of the page logs on
      persister.persist(event("to1", "to1", "watched action", "watched goes on"));

      // THEN: it does
      assertEquals(
          List.of("watched goes on"), messagesOf(List.of(awaitChanges(stream, 2, UPDATE_TIMEOUT))));
    }
  }

  /**
   * A browser which connects again after its stream broke names the last event it received, which
   * counts the events of the trace which went out: the new stream continues behind it, whatever the
   * {@code after} of its address says.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceStreamContinuesBehindTheLastEventTheBrowserReceived(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a trace of three events
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persister.persist(event("tc1", "tc1", "root action", "first message"));
      persister.persist(event("tc1", "tc1", "root action", "second message"));
      persister.persist(event("tc1", "tc1", "root action", "third message"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));

      // WHEN: the browser connects again behind the event which counted two events
      MvcActions.EventStream stream =
          mvc.openEventStream("/api/traces/tc1/live-updates?after=1", header("Last-Event-ID", "2"));

      // THEN: the stream carries the third event only, and its id counts three
      StreamEvent first = awaitChanges(stream);
      assertEquals(List.of("third message"), messagesOf(json(first)));
      assertEquals("3", first.id);

      // AND: a browser which received every event which went out receives none
      MvcActions.EventStream complete =
          mvc.openEventStream("/api/traces/tc1/live-updates", header("Last-Event-ID", "3"));
      StreamEvent last = awaitChanges(complete);
      assertTrue(json(last).get("events").isEmpty(), last.data);
      assertEquals(List.of("tc1"), spanIdsOf(json(last)));
    }
  }

  /**
   * A page which went away is forgotten: nothing the persister stores afterwards is collected for
   * it, so no update is scheduled for it anymore.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void tracePageWhichWentAwayIsForgotten(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a page about a trace, watching for live updates
      LogsIndexTestContext.deleteStoredRows(ctx);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persister.persist(event("tf1", "tf1", "watched action", "watched message"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));
      MvcActions.EventStream stream = mvc.openEventStream("/api/traces/tf1/live-updates?after=1");
      awaitChanges(stream);
      CountingUpdatesExecutor executor = ctx.getBean(CountingUpdatesExecutor.class);

      // WHEN: the browser goes away, and the trace logs on afterwards
      stream.browserGoesAway();
      awaitEnded(stream, UPDATE_TIMEOUT);
      int updatesScheduledBefore = executor.scheduledUpdates.get();
      persister.persist(event("tf1", "tf1", "watched action", "nobody watches"));

      // THEN: no update is scheduled for the page anymore, and its stream carries nothing more
      Thread.sleep(SILENCE.toMillis());
      assertEquals(
          updatesScheduledBefore,
          executor.scheduledUpdates.get(),
          "no update may be scheduled for a forgotten page");
      assertEquals(1, completeEvents(stream.events(), CHANGES_EVENT).size(), stream.events());
    }
  }

  /**
   * A stream of a trace page needs to know how many events the page holds: a request which tells it
   * neither in its address nor through the last event the browser received is refused.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceStreamIsRefusedWhenThePageTellsNoEventCount(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a trace of one event
      LogsIndexTestContext.deleteStoredRows(ctx);
      ctx.getBean(LogsPersistService.class)
          .persist(event("tr1", "tr1", "root action", "root message"));
      MvcActions mvc =
          MvcActions.standalone(
              ctx.getBean(Gson.class), ctx.getBean(LiveUpdatesRestController.class));

      // WHEN: the page opens its stream without telling how many events it holds
      mvc.get("/api/traces/tr1/live-updates");

      // THEN: the request is refused
      assertEquals(500, mvc.status(), mvc.body());
    }
  }

  /**
   * Builds the application context of the live updates for the given database profile around the
   * production configuration of the data layer, of the log storage and of the traces index.
   *
   * @param profile {@code db-postgresql} or {@code db-mariadb}
   */
  private AnnotationConfigApplicationContext buildContext(String profile) {
    JdbcDatabaseContainer<?> container = "db-postgresql".equals(profile) ? POSTGRES : MARIADB;
    AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
    ctx.getEnvironment().setActiveProfiles(profile);
    // The shipped property file is the last source, as Spring Boot arranges it: it holds the
    // default values of the properties which the beans of the application read
    ctx.getEnvironment().getPropertySources().addLast(shippedApplicationProperties());
    ctx.getEnvironment()
        .getPropertySources()
        .addFirst(
            new MapPropertySource(
                "integration-test",
                Map.of(
                    "db.url", container.getJdbcUrl(),
                    "db.username", container.getUsername(),
                    "db.password", container.getPassword(),
                    "logdata.storage.base-path", basePath.toString())));
    ctx.register(LiveUpdatesItConfig.class);
    ctx.refresh();
    return ctx;
  }

  /** Returns the shipped property file of the application. */
  private static ResourcePropertySource shippedApplicationProperties() {
    try {
      return new ResourcePropertySource(new ClassPathResource("application.properties"));
    } catch (IOException e) {
      throw new IllegalStateException("The application properties file cannot be read", e);
    }
  }

  /** Holds a monotonic event time, so that every event of a test is newer than the ones before. */
  private static long eventTime = System.currentTimeMillis();

  /** Returns a root span event of the service which the tests list. */
  private static LogEventData event(String traceId, String spanId, String action, String message) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(traceId);
    ret.setSpanId(spanId);
    ret.setTimeStamp(++eventTime);
    ret.setMessage(message);
    ret.setSeverity("INFO");
    ret.setThread("it-thread");
    ret.setLoggerName("dlog.it.TestLogger");
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");
    ret.setAction(action);
    return ret;
  }

  /** Returns a root span event which carries an exception. */
  private static LogEventData exceptionEvent(String traceId, String spanId, String message) {
    LogEventData ret = event(traceId, spanId, "failing action", "it failed");
    ExceptionDescription exception = new ExceptionDescription();
    exception.setExceptionClass("java.lang.RuntimeException");
    exception.setMessage(message);
    ret.setExceptionsChain(new ExceptionDescription[] {exception});
    return ret;
  }

  /** Returns an event of a span nested in the given span. */
  private static LogEventData childEvent(
      String traceId, String spanId, String parentSpanId, String action, String message) {
    LogEventData ret = event(traceId, spanId, action, message);
    ret.setParentSpanId(parentSpanId);
    return ret;
  }

  /** Returns a root span event whose exception carries a stack trace. */
  private static LogEventData exceptionEventWithFrames(
      String traceId, String spanId, String message) {
    LogEventData ret = event(traceId, spanId, "failing action", "it failed");
    StackTraceRow frame = new StackTraceRow();
    frame.setClassName("com.acme.Foo");
    frame.setMethodName("bar");
    frame.setFileName("Foo.java");
    frame.setLineNumber(10);
    ExceptionDescription exception = new ExceptionDescription();
    exception.setExceptionClass("java.lang.RuntimeException");
    exception.setMessage(message);
    exception.setStackTrace(new StackTraceRow[] {frame});
    ret.setExceptionsChain(new ExceptionDescription[] {exception});
    return ret;
  }

  /**
   * Returns the complete events of the given name which the stream carries, in their order. An
   * event whose data the server is still writing counts as none.
   */
  private static List<StreamEvent> completeEvents(String events, String eventName) {
    List<StreamEvent> ret = new ArrayList<>();
    for (String eventBlock : events.split("\n\n")) {
      if (!eventBlock.startsWith("event:" + eventName + "\n")) {
        continue;
      }
      String id = null;
      String data = null;
      for (String line : eventBlock.split("\n")) {
        if (line.startsWith("id:")) {
          id = line.substring("id:".length());
        } else if (line.startsWith("data:")) {
          data = line.substring("data:".length());
        }
      }
      if (data != null && !data.isEmpty()) {
        ret.add(new StreamEvent(id, data));
      }
    }
    return ret;
  }

  /**
   * Waits until the stream of a trace page carries a {@code changes} event and returns the first.
   */
  private static StreamEvent awaitChanges(MvcActions.EventStream stream) throws Exception {
    return awaitChanges(stream, 1, UPDATE_TIMEOUT);
  }

  /**
   * Waits until the stream of a trace page carries the given number of {@code changes} events and
   * returns that one.
   */
  private static StreamEvent awaitChanges(
      MvcActions.EventStream stream, int number, Duration timeout) throws Exception {
    long deadline = System.currentTimeMillis() + timeout.toMillis();
    List<StreamEvent> found = completeEvents(stream.events(), CHANGES_EVENT);
    while (found.size() < number && System.currentTimeMillis() < deadline) {
      Thread.sleep(50);
      found = completeEvents(stream.events(), CHANGES_EVENT);
    }
    assertTrue(
        found.size() >= number,
        "the stream must carry " + number + " events " + CHANGES_EVENT + ": " + stream.events());
    return found.get(number - 1);
  }

  /**
   * Waits until the {@code changes} events of the stream of a trace page carry the given number of
   * events of the trace together, and returns every one of them.
   */
  private static List<StreamEvent> awaitChangesCarrying(
      MvcActions.EventStream stream, int traceEvents, Duration timeout) throws Exception {
    long deadline = System.currentTimeMillis() + timeout.toMillis();
    List<StreamEvent> found = completeEvents(stream.events(), CHANGES_EVENT);
    while (carriedEvents(found) < traceEvents && System.currentTimeMillis() < deadline) {
      Thread.sleep(50);
      found = completeEvents(stream.events(), CHANGES_EVENT);
    }
    assertTrue(
        carriedEvents(found) >= traceEvents,
        "the stream must carry " + traceEvents + " events of the trace: " + stream.events());
    return found;
  }

  /** Returns how many events of the trace the {@code changes} events carry together. */
  private static int carriedEvents(List<StreamEvent> changes) {
    int ret = 0;
    for (StreamEvent change : changes) {
      ret += json(change).get("events").size();
    }
    return ret;
  }

  /** Returns the payload of one {@code changes} event as JSON. */
  private static JsonNode json(StreamEvent changes) {
    try {
      return JSON.readTree(changes.data);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("The payload of an event of the stream is not JSON", e);
    }
  }

  /** Returns the messages of the events of the trace which the {@code changes} events carry. */
  private static List<String> messagesOf(List<StreamEvent> changes) {
    List<String> ret = new ArrayList<>();
    for (StreamEvent change : changes) {
      ret.addAll(messagesOf(json(change)));
    }
    return ret;
  }

  /** Returns the messages of the events of the trace which one {@code changes} event carries. */
  private static List<String> messagesOf(JsonNode changes) {
    List<String> ret = new ArrayList<>();
    changes.get("events").forEach(event -> ret.add(event.get("event").get("message").asText()));
    return ret;
  }

  /** Returns the ids of the spans which one {@code changes} event carries, in their order. */
  private static List<String> spanIdsOf(JsonNode changes) {
    List<String> ret = new ArrayList<>();
    changes.get("spans").forEach(item -> ret.add(item.get("span").get("id").asText()));
    return ret;
  }

  /** Returns the ids of the spans of which one {@code changes} event says the page shows events. */
  private static List<String> selectedSpanIdsOf(JsonNode changes) {
    List<String> ret = new ArrayList<>();
    changes
        .get("spans")
        .forEach(
            item -> {
              if (item.get("selected").asBoolean()) {
                ret.add(item.get("span").get("id").asText());
              }
            });
    return ret;
  }

  /**
   * Returns what the {@code changes} events say about the span, as it was said last: the span with
   * whether the page shows its events.
   */
  private static JsonNode spanMentioned(List<StreamEvent> changes, String spanId) {
    JsonNode ret = null;
    for (StreamEvent change : changes) {
      for (JsonNode item : json(change).get("spans")) {
        if (spanId.equals(item.get("span").get("id").asText())) {
          ret = item;
        }
      }
    }
    assertTrue(ret != null, "the span " + spanId + " must be mentioned: " + changes);
    return ret;
  }

  /** One complete event of a stream: its id when it carries one, and its data. */
  private static final class StreamEvent {
    final String id;
    final String data;

    StreamEvent(String id, String data) {
      this.id = id;
      this.data = data;
    }

    @Override
    public String toString() {
      return "id " + id + ": " + data;
    }
  }

  /** Returns the span ids of the rendered rows, in their order. */
  private static List<String> spanIdsOf(List<String> rowsHtml) {
    return rowsHtml.stream().map(LiveUpdatesRestControllerIntegrationTest::spanIdOf).toList();
  }

  /** Returns the span id which the rendered row carries for the stream of live updates. */
  private static String spanIdOf(String rowHtml) {
    String attribute = "data-span-id=\"";
    int start = rowHtml.indexOf(attribute);
    assertTrue(start >= 0, rowHtml);
    start += attribute.length();
    return rowHtml.substring(start, rowHtml.indexOf('"', start));
  }

  /** Returns how often the part occurs in the whole. */
  private static int occurrences(String whole, String part) {
    return whole.split(part, -1).length - 1;
  }

  /**
   * Waits until the stream carries an event of the given name and returns the data of the first
   * one.
   *
   * @throws AssertionError when the stream carries none within the timeout
   */
  private static String awaitEvent(MvcActions.EventStream stream, String eventName)
      throws Exception {
    return awaitEvent(stream, eventName, UPDATE_TIMEOUT);
  }

  private static String awaitEvent(
      MvcActions.EventStream stream, String eventName, Duration timeout) throws Exception {
    long deadline = System.currentTimeMillis() + timeout.toMillis();
    String data = findEventData(stream.events(), eventName);
    while (data == null && System.currentTimeMillis() < deadline) {
      Thread.sleep(50);
      data = findEventData(stream.events(), eventName);
    }
    assertTrue(
        data != null, "the stream must carry an event " + eventName + ": " + stream.events());
    return data;
  }

  /**
   * Returns the data of the first complete event of the given name which the stream carries, and
   * {@code null} while it carries none. An event whose data the server is still writing counts as
   * none.
   */
  private static String findEventData(String events, String eventName) {
    for (String eventBlock : events.split("\n\n")) {
      if (eventBlock.startsWith("event:" + eventName + "\ndata:")) {
        String data = eventBlock.substring(("event:" + eventName + "\ndata:").length());
        return data.isEmpty() ? null : data;
      }
    }
    return null;
  }

  /** Waits until the stream ends and returns what it carried. */
  private static String awaitEnded(MvcActions.EventStream stream, Duration timeout)
      throws Exception {
    long deadline = System.currentTimeMillis() + timeout.toMillis();
    while (!stream.isEnded() && System.currentTimeMillis() < deadline) {
      Thread.sleep(50);
    }
    assertTrue(stream.isEnded(), "the stream must end: " + stream.events());
    return stream.events();
  }

  /**
   * The executor of the live updates as the tests need it: it counts the updates it is asked to
   * run.
   */
  static class CountingUpdatesExecutor extends ScheduledThreadPoolExecutor {
    final AtomicInteger scheduledUpdates = new AtomicInteger();

    CountingUpdatesExecutor() {
      super(2, namedThreads());
    }

    @Override
    public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
      scheduledUpdates.incrementAndGet();
      return super.schedule(command, delay, unit);
    }

    private static ThreadFactory namedThreads() {
      AtomicInteger threadNumbers = new AtomicInteger();
      return runnable -> {
        Thread thread = new Thread(runnable, "dlog-live-it-" + threadNumbers.incrementAndGet());
        thread.setDaemon(true);
        return thread;
      };
    }
  }

  /**
   * Provides the live updates around the production configuration of the data layer, of the log
   * storage and of the traces index, and what a test of the pages needs around the controllers.
   */
  @Configuration
  @Import({
    EasyCrudConfigPostgres.class,
    EasyCrudConfigMariaDB.class,
    DataAccessConfig.class,
    LogsPersistConfig.class,
    TracesIndexConfig.class
  })
  static class LiveUpdatesItConfig {

    @Bean
    DataSource dataSource(
        @Value("${db.url}") String url,
        @Value("${db.username}") String username,
        @Value("${db.password}") String password) {
      return new DriverManagerDataSource(url, username, password);
    }

    @Bean
    SpringLiquibase springLiquibase(DataSource dataSource) {
      SpringLiquibase ret = new SpringLiquibase();
      ret.setDataSource(dataSource);
      ret.setChangeLog("classpath:/db/changelog/db.changelog-master.yaml");
      return ret;
    }

    // The application gets transaction management from Spring Boot, so it is registered here
    @Bean
    PlatformTransactionManager transactionManager(DataSource dataSource) {
      return new DataSourceTransactionManager(dataSource);
    }

    /** Is what the fragments of the index page are rendered against, see TracesIndexConfig. */
    @Bean
    ServletContext servletContext() {
      return new MockServletContext();
    }

    /** Resolves the templates the same way the application does. */
    @Bean
    SpringTemplateEngine templateEngine() {
      ClassLoaderTemplateResolver templateResolver = new ClassLoaderTemplateResolver();
      templateResolver.setPrefix("templates/");
      templateResolver.setSuffix(".html");
      templateResolver.setTemplateMode(TemplateMode.HTML);
      templateResolver.setCharacterEncoding("UTF-8");
      SpringTemplateEngine ret = new SpringTemplateEngine();
      ret.setTemplateResolver(templateResolver);
      return ret;
    }

    @Bean(destroyMethod = "shutdown")
    CountingUpdatesExecutor liveUpdatesExecutor() {
      return new CountingUpdatesExecutor();
    }

    /** Is registered like LiveUpdatesConfig registers it, around the executor of the tests. */
    @Bean
    LiveUpdatesRegistry liveUpdatesRegistry(
        TracesIndexService tracesIndexService,
        IndexFragmentsRenderer indexFragmentsRenderer,
        SpanRowService spanRowService,
        ExceptionInstanceRowService exceptionInstanceRowService,
        LogLinesIoService logLinesIoService,
        TraceEventsEnricher traceEventsEnricher,
        Gson gson,
        CountingUpdatesExecutor liveUpdatesExecutor) {
      return new LiveUpdatesRegistryImpl(
          tracesIndexService,
          indexFragmentsRenderer,
          spanRowService,
          exceptionInstanceRowService,
          logLinesIoService,
          traceEventsEnricher,
          gson,
          liveUpdatesExecutor);
    }

    @Bean
    IndexController indexController(TracesIndexService tracesIndexService) {
      return new IndexController(tracesIndexService);
    }

    /** Is registered the way the component scan finds it, for the page which renders the switch. */
    @Bean
    TraceController traceController(
        SpanRowService spanRowService, RawTraceRenderer rawTraceRenderer) {
      return new TraceController(spanRowService, rawTraceRenderer);
    }

    @Bean
    LiveUpdatesRestController liveUpdatesRestController(
        LiveUpdatesRegistry liveUpdatesRegistry, TracesIndexService tracesIndexService) {
      return new LiveUpdatesRestController(liveUpdatesRegistry, tracesIndexService);
    }

    @Bean
    LogSearchProgressRestController logSearchProgressRestController(
        LogSearchProgressRegistry logSearchProgressRegistry,
        TracesIndexService tracesIndexService) {
      return new LogSearchProgressRestController(logSearchProgressRegistry, tracesIndexService);
    }
  }
}
