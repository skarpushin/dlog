package org.dlog.webapp.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.Cookie;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.dlog.shared.Actions;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.MenuLinks;
import org.dlog.webapp.MvcActions;
import org.dlog.webapp.config.EasyCrudConfigMariaDB;
import org.dlog.webapp.config.EasyCrudConfigPostgres;
import org.dlog.webapp.config.TracesIndexConfig;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowDao;
import org.dlog.webapp.db.dao.ExceptionInstanceRowDaoImpl;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.dao.FileShardBlockRowDaoImpl;
import org.dlog.webapp.db.dao.FileShardBlockRowService;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.db.dao.SpanRowDao;
import org.dlog.webapp.db.dao.SpanRowDaoImpl;
import org.dlog.webapp.db.dao.SpanRowParameterSourceBuilder;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.db.validation.OwnCodePackageRowValidation;
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;
import org.dlog.webapp.logs_persister.FileShard;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistListenerNoOpImpl;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.logs_persister.PersistedBytesCounter;
import org.dlog.webapp.logs_persister.impl.ExceptionHashCalculatorImpl;
import org.dlog.webapp.logs_persister.impl.FileShardBlockDirectoryImpl;
import org.dlog.webapp.logs_persister.impl.LogLinesIoServiceShardFilesImpl;
import org.dlog.webapp.logs_persister.impl.LogsPersistServiceImpl;
import org.dlog.webapp.logs_persister.impl.OwnCodePackagesImpl;
import org.dlog.webapp.metrics.LogEventsRateCounter;
import org.dlog.webapp.metrics.impl.LogEventsRateCounterImpl;
import org.dlog.webapp.traces.RawTraceRenderer;
import org.dlog.webapp.traces.impl.RawTraceRendererImpl;
import org.dlog.webapp.traces_index.LogSearchProgressRegistry;
import org.dlog.webapp.traces_index.LogSearchProgressRestController;
import org.dlog.webapp.traces_index.SpansListDto;
import org.dlog.webapp.traces_index.TracesIndexService;
import org.dlog.webapp.traces_index.impl.LogSearchProgressRegistryImpl;
import org.dlog.webapp.utils.TimeZones;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.ui.Model;
import org.summerb.easycrud.scaffold.EasyCrudScaffold;
import org.summerb.validation.ValidationContextFactory;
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
 * Integration test for the {@code noTraceId} marker and the trace/span text rendering of {@link
 * IndexController}.
 *
 * <p>Events whose action starts with {@link Actions#NO_TRACE_ID_PREFIX} must be persisted with the
 * {@code spans.no_trace_id} flag, which must stay sticky for the span's lifetime; the default
 * traces list must hide such spans unless the {@code show-no-trace-id} filter is on. Trace and span
 * text views must precede log lines with headers of the displayed SpanRows.
 *
 * <p>Runs against real PostgreSQL and MariaDB containers using the production dialect
 * configurations and the Liquibase schema. Span updates are deferred by the persister, so DB
 * assertions poll until the deferred flush happens.
 *
 * <p>The class is skipped automatically when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class IndexControllerIntegrationTest {

  private static final Duration SPAN_FLUSH_MAX_AGE = Duration.ofSeconds(2);
  private static final Duration SPAN_FLUSH_POLLING = Duration.ofSeconds(2);
  private static final String DB_PASSWORD = "dlog-it-password";

  /** Holds the id under which a test page watches a log-contents search. */
  private static final String SEARCH_ID = "0123456789abcdef0123456789abcdef";

  /** Holds the id under which a test page watches one more log-contents search. */
  private static final String SECOND_SEARCH_ID = "fedcba9876543210fedcba9876543210";

  /**
   * Holds the date of the file shards which the block directory names for the traces inserted in
   * bulk. A log-contents search reads one file shard once however many traces it holds, so every
   * such trace gets a directory row naming a file shard of its own, which holds no file.
   */
  private static final LocalDate FILE_SHARD_DATE_OF_BULK_SPANS = LocalDate.of(2000, 1, 1);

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

  static Stream<Arguments> databases() {
    return Stream.of(
        Arguments.of("postgres", "db-postgresql", "P"), Arguments.of("mariadb", "db-mariadb", "M"));
  }

  @TempDir Path lineFilesDir;

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void noTraceIdFlagIsPersistedAndSticky(String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      cleanLogDataTables(jdbc);

      // Span created from a "no TraceID:" event must be marked right away
      String markedSpan = "mn" + dbCode + "1";
      persister.persist(
          event(
              "m" + dbCode + "1", markedSpan, Actions.NO_TRACE_ID_PREFIX + " worker-1", "orphan"));
      assertTrue(waitForSpanFlag(jdbc, markedSpan, true), "noTraceId event must mark the span");

      // Span from a regular event must stay unmarked; a follow-up regular event goes through the
      // deferred UPDATE (which now includes no_trace_id) and must keep the flag false
      String normalSpan = "nn" + dbCode + "1";
      persister.persist(event("n" + dbCode + "1", normalSpan, "do work", "first"));
      assertTrue(waitForSpanFlag(jdbc, normalSpan, false), "regular span must not be marked");
      LogEventData normalFollowUp = event("n" + dbCode + "1", normalSpan, "do work", "second");
      persister.persist(normalFollowUp);
      waitUntilSpanFinishedAt(jdbc, normalSpan, normalFollowUp.getTimeStamp());
      assertEquals(
          Boolean.FALSE,
          readSpanFlag(jdbc, normalSpan),
          "regular span must stay unmarked after UPDATE");

      // Regular span later receiving a "no TraceID:" event must get marked and stay marked
      String stickySpan = "sn" + dbCode + "1";
      persister.persist(event("s" + dbCode + "1", stickySpan, "do work", "first"));
      assertTrue(waitForSpanFlag(jdbc, stickySpan, false), "span starts unmarked");
      persister.persist(
          event(
              "s" + dbCode + "1", stickySpan, Actions.NO_TRACE_ID_PREFIX + " worker-2", "orphan"));
      assertTrue(waitForSpanFlag(jdbc, stickySpan, true), "marking event must propagate the flag");
      LogEventData stickyFollowUp = event("s" + dbCode + "1", stickySpan, "do work", "second");
      persister.persist(stickyFollowUp);
      waitUntilSpanFinishedAt(jdbc, stickySpan, stickyFollowUp.getTimeStamp());
      assertTrue(readSpanFlag(jdbc, stickySpan), "mark must stay sticky after regular events");
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void indexHidesNoTraceIdSpansByDefaultAndShowsThemOnFilter(
      String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      IndexController controller = ctx.getBean(IndexController.class);
      cleanLogDataTables(jdbcTemplate(ctx));

      String normalTrace = "if" + dbCode + "1";
      String markedTrace = "ig" + dbCode + "1";
      persister.persist(event(normalTrace, "in" + dbCode + "1", "regular action", "hello"));
      persister.persist(
          event(markedTrace, "io" + dbCode + "1", Actions.NO_TRACE_ID_PREFIX + " worker-3", "hey"));

      // Default: only the regular span is listed
      SpansListDto defaultResult = queryIndex(controller, false, null);
      assertEquals(1, defaultResult.getItems().size(), "marked span must be hidden by default");
      assertEquals(
          List.of(normalTrace),
          defaultResult.getItems().stream().map(x -> x.getTraceId()).toList());

      // Filter on: both spans are listed (list is ordered by finishedAt desc, compare unordered)
      SpansListDto filteredResult = queryIndex(controller, true, null);
      assertEquals(2, filteredResult.getItems().size(), "filter must reveal the marked span");
      List<String> filteredTraceIds =
          filteredResult.getItems().stream().map(x -> x.getTraceId()).toList();
      assertEquals(Set.of(normalTrace, markedTrace), Set.copyOf(filteredTraceIds));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void tenantIdIsPersistedAndFilterable(String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      IndexController controller = ctx.getBean(IndexController.class);
      cleanLogDataTables(jdbc);

      String tenantTrace = "tt" + dbCode + "1";
      String otherTrace = "tv" + dbCode + "1";
      LogEventData withTenant =
          event(tenantTrace, "ts" + dbCode + "1", "tenant action", "hello tenant");
      withTenant.setTenantId("tenant-" + dbCode);
      persister.persist(withTenant);
      persister.persist(event(otherTrace, "tw" + dbCode + "1", "other action", "hello other"));

      // Span rows are created (not deferred) right away, so the column can be read directly.
      // An over-long tenant must be trimmed to the 36-char column width, while a full UUID
      // tenant (exactly 36 chars) must be stored as-is
      String longTenant = "tenant-0123456789-0123456789-0123456789";
      String longTenantPrefix = longTenant.substring(0, 36);
      LogEventData longTenantEvent =
          event(tenantTrace + "x", "tx" + dbCode + "1", "long tenant action", "hello long");
      longTenantEvent.setTenantId(longTenant + "-this-part-must-be-trimmed");
      persister.persist(longTenantEvent);
      assertEquals(
          longTenantPrefix,
          readSpanTenant(jdbc, "tx" + dbCode + "1"),
          "over-long tenant must be trimmed to the column size");
      String uuidTenant = "01234567-89ab-cdef-0123-456789abcdef";
      LogEventData uuidTenantEvent =
          event(tenantTrace + "u", "ts" + dbCode + "u", "uuid tenant action", "hello uuid");
      uuidTenantEvent.setTenantId(uuidTenant);
      persister.persist(uuidTenantEvent);
      assertEquals(
          uuidTenant,
          readSpanTenant(jdbc, "ts" + dbCode + "u"),
          "36-char UUID tenant must be stored untrimmed");
      assertEquals(
          "tenant-" + dbCode,
          readSpanTenant(jdbc, "ts" + dbCode + "1"),
          "tenant id must be persisted on the span row");
      assertNull(
          readSpanTenant(jdbc, "tw" + dbCode + "1"), "span without tenant must have no tenant id");

      // Filter by tenant: only the matching span is listed
      SpansListDto filtered = queryIndexByTenant(controller, "tenant-" + dbCode);
      assertEquals(1, filtered.getItems().size(), "tenant filter must match only the tenant span");
      assertEquals(
          List.of(tenantTrace), filtered.getItems().stream().map(x -> x.getTraceId()).toList());

      // A non-matching tenant returns nothing
      assertTrue(queryIndexByTenant(controller, "no-such-tenant").getItems().isEmpty());
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void overLongFieldsAreTrimmedToExactColumnWidths(String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      cleanLogDataTables(jdbc);

      // Values longer than a column are cut to exactly its width, so a value as long as the
      // column itself must be stored untrimmed (50-char user, 128-char action, ...)
      String user50 = "u".repeat(50);
      String action128 = "a".repeat(128);
      String serviceName39 = "s".repeat(39);
      String serviceVersion30 = "v".repeat(30);
      String ip39 = "9".repeat(39);
      String nodeName39 = "n".repeat(39);
      String spanId = "tlong" + dbCode;
      LogEventData longFields =
          event("t8" + dbCode + "1", spanId, action128 + "-tail", "hello long fields");
      longFields.setUser(user50 + "-tail");
      longFields.setServiceName(serviceName39 + "-tail");
      longFields.setServiceVersion(serviceVersion30 + "-tail");
      longFields.setNodeIp(ip39 + "-tail");
      longFields.setNodeName(nodeName39 + "-tail");
      longFields.setIp(ip39 + "-tail");
      persister.persist(longFields);

      assertEquals(
          user50, readSpanColumn(jdbc, spanId, "user_id"), "user must keep the full column width");
      assertEquals(
          action128,
          readSpanColumn(jdbc, spanId, "action"),
          "action must keep the full column width");
      assertEquals(serviceName39, readSpanColumn(jdbc, spanId, "service_name"));
      assertEquals(serviceVersion30, readSpanColumn(jdbc, spanId, "service_version"));
      assertEquals(ip39, readSpanColumn(jdbc, spanId, "node_ip"));
      assertEquals(nodeName39, readSpanColumn(jdbc, spanId, "node_name"));
      assertEquals(ip39, readSpanColumn(jdbc, spanId, "ip"));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceAndSpanViewsRenderSpanRowHeaders(String db, String profile, String dbCode)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      TraceController controller = ctx.getBean(TraceController.class);
      cleanLogDataTables(jdbcTemplate(ctx));

      // Canonical client shape: root span id == trace id, its child references the trace id and
      // the grandchild references the child span id. Monotonic event times keep startedAt order.
      String traceId = "th" + dbCode + "1";
      String childSpan = "ch" + dbCode + "1";
      String grandchildSpan = "gc" + dbCode + "1";
      LogEventData root = event(traceId, traceId, "parent action", "root message");
      LogEventData child = event(traceId, childSpan, "child action", "child message");
      child.setParentSpanId(traceId);
      LogEventData grandchild =
          event(traceId, grandchildSpan, "grandchild action", "grandchild message");
      grandchild.setParentSpanId(childSpan);
      persister.persist(root);
      persister.persist(child);
      persister.persist(grandchild);

      // Trace view: headers of all spans of the trace, each listing all SpanRow fields.
      // Log lines are only readable after the deferred close of the trace stream, so poll.
      String traceView =
          renderWhenReady(controller, "/trace/" + traceId, "child message", null, null);
      assertTrue(traceView.contains("Trace ID: " + traceId));
      assertTrue(traceView.contains("Child Span ID: " + childSpan));
      assertTrue(traceView.contains("Span ID: " + grandchildSpan + ", Child of: " + childSpan));
      assertHeaderFields(traceView);
      assertTrue(traceView.contains("action:          parent action"));
      assertTrue(traceView.contains("action:          child action"));
      assertTrue(traceView.contains("action:          grandchild action"));
      assertTrue(traceView.contains("user ID:         <not specified>"));
      assertTrue(traceView.contains("root message"), "log lines must follow the headers");
      assertTrue(traceView.contains("child message"));
      assertTrue(traceView.contains("grandchild message"));

      // Span view (non-recursive): header of this span only
      String spanView =
          renderWhenReady(controller, "/span/" + traceId, "root message", "false", null);
      assertTrue(spanView.contains("Trace ID: " + traceId));
      assertFalse(spanView.contains("Child Span ID: "), "child header must not be rendered");
      assertFalse(spanView.contains("Child of: "), "root span has no parent span");
      assertHeaderFields(spanView);
      assertTrue(spanView.contains("root message"));
      assertFalse(spanView.contains("child message"), "child lines must not be rendered");
      assertFalse(spanView.contains("grandchild message"), "grandchild lines must not be rendered");

      // Span view (recursive): headers of this and child spans
      String spanRecursiveView =
          renderWhenReady(controller, "/span/" + traceId, "grandchild message", "true", null);
      assertTrue(spanRecursiveView.contains("Trace ID: " + traceId));
      assertTrue(spanRecursiveView.contains("Child Span ID: " + childSpan));
      assertTrue(
          spanRecursiveView.contains("Span ID: " + grandchildSpan + ", Child of: " + childSpan));
      assertHeaderFields(spanRecursiveView);
      assertTrue(spanRecursiveView.contains("root message"));
      assertTrue(spanRecursiveView.contains("child message"));
      assertTrue(spanRecursiveView.contains("grandchild message"));
    }
  }

  /**
   * The trace page (shared by the trace and the span URLs) renders the events the server enriched:
   * it loads them from the events endpoint and shows the title and the stack traces the server
   * formatted, with the filtered stack trace attached to an exception, carrying no logic of its
   * own.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void tracePageAndSpanPageRenderTheEventsEndpoint(String db, String profile, String dbCode)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      cleanLogDataTables(jdbcTemplate(ctx));
      String traceId = "tp" + dbCode;
      persister.persist(event(traceId, "tp" + dbCode, "trace action", "hey"));
      MvcActions mvc =
          MvcActions.renderingPages(
              ctx.getBean(IndexController.class), ctx.getBean(TraceController.class));

      String tracePage = mvc.get("/trace/" + traceId).body();
      assertEquals(200, mvc.status(), "trace page");
      String spanPage = mvc.get("/span/tp" + dbCode).body();
      assertEquals(200, mvc.status(), "span page");

      for (String page : List.of(tracePage, spanPage)) {
        assertTrue(page.contains("'/api/traces/' + encodeURIComponent(traceId) + '/events'"), page);
        assertTrue(page.contains("exception.title"), page);
        assertTrue(page.contains("exception.stackTraceText"), page);
        assertTrue(page.contains("exception.filteredStackTraceText"), page);
        // The toggle of a stack trace names the state it shows
        assertTrue(
            page.contains("filtered ? 'Showing filtered results' : 'Showing raw results'"), page);
      }
    }
  }

  /**
   * The index page and the trace page offer a user who may only read every page which reads the
   * stored logs and no page which configures the WebUI, and link to the configuration pages only
   * for a user who may configure.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void indexAndTracePagesOfferOnlyTheMenuItemsWhichLeadToAPageOfTheUser(
      String db, String profile, String dbCode) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      cleanLogDataTables(jdbcTemplate(ctx));
      String traceId = "menu" + dbCode;
      persister.persist(event(traceId, "menu" + dbCode, "menu action", "hey"));
      MvcActions mvc =
          MvcActions.renderingPages(
              ctx.getBean(IndexController.class), ctx.getBean(TraceController.class));

      String indexPage = mvc.pageOfUser("/", "DLOG_READ");
      String tracePage = mvc.pageOfUser("/trace/" + traceId, "DLOG_READ");
      String indexPageOfAdmin = mvc.pageOfUser("/", "ADMIN");

      assertEquals(200, mvc.status());
      MenuLinks.assertMenuOfReader(indexPage);
      MenuLinks.assertMenuOfReader(tracePage);
      // The index page links to the Credentials page, and to Own code packages only the
      // own-code-packages page itself does
      MenuLinks.assertLinksTo(indexPageOfAdmin, MenuLinks.READING_PAGES);
      MenuLinks.assertLinksTo(indexPageOfAdmin, List.of("/ingestion-credentials"));
    }
  }

  /**
   * The raw views of a trace and of a span write the exceptions of an event the way Java prints a
   * stack trace: the title of every exception followed by its frames, indented and starting with
   * {@code at}, and the title of a cause preceded by {@code Caused by:}.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceAndSpanRawViewsWriteExceptionsAsAStackTrace(String db, String profile, String dbCode)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      TraceController controller = ctx.getBean(TraceController.class);
      cleanLogDataTables(jdbcTemplate(ctx));
      String traceId = "tx" + dbCode + "1";
      LogEventData event = event(traceId, traceId, "failing action", "could not load the document");
      event.setSeverity("ERROR");
      event.setExceptionsChain(
          new ExceptionDescription[] {
            exception(
                "com.acme.DocumentLoadException",
                "the document is not available",
                frame("com.acme.DocumentLoader", "load", "DocumentLoader.java", 45),
                frame("lib.Dispatcher", "dispatch", "Dispatcher.java", 31)),
            exception(
                "java.io.IOException",
                "file is missing",
                frame("lib.FileSource", "read", "FileSource.java", 88))
          });
      persister.persist(event);
      // the chain follows the log line of the event, and an empty line follows the chain
      String stackTrace =
          "could not load the document\n"
              + "com.acme.DocumentLoadException: the document is not available\n"
              + "    at com.acme.DocumentLoader.load(DocumentLoader.java:45)\n"
              + "    at lib.Dispatcher.dispatch(Dispatcher.java:31)\n"
              + "Caused by: java.io.IOException: file is missing\n"
              + "    at lib.FileSource.read(FileSource.java:88)\n"
              + "\n";

      // WHEN
      String traceView =
          renderWhenReady(
              controller, "/trace/" + traceId, "could not load the document", null, null);
      String spanView =
          renderWhenReady(
              controller, "/span/" + traceId, "could not load the document", "false", null);

      // THEN
      for (String view : List.of(traceView, spanView)) {
        assertTrue(view.contains(stackTrace), view);
      }
    }
  }

  /**
   * The index page renders the finished time of each listed trace in the timezone of the {@code
   * timezone} cookie: an absent cookie means UTC (the default), an {@code Europe/Berlin} cookie
   * shifts the rendering by the Berlin offset.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void indexTimestampsRenderInTimezoneFromCookie(String db, String profile, String dbCode)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      IndexController controller = ctx.getBean(IndexController.class);
      cleanLogDataTables(jdbcTemplate(ctx));

      persister.persist(event("tz" + dbCode + "1", "tz" + dbCode + "1", "tz action", "hey"));

      // No cookie: the default zone is reported and used for rendering
      SpansListDto utcResult = queryIndex(controller, false, null);
      assertEquals(TimeZones.DEFAULT_ZONE, utcResult.getTimezone(), "no cookie must mean UTC");
      SpanRow span = utcResult.getItems().get(0);
      String utcCell = renderedTimestampCell(span.getFinishedAt(), TimeZones.DEFAULT_ZONE);
      MvcActions mvc = MvcActions.renderingPages(controller);
      assertTrue(
          mvc.get("/").body().contains(utcCell), "no cookie must render the timestamp in UTC");

      // Europe/Berlin cookie: the reported zone and the rendering follow the cookie
      SpansListDto berlinResult = queryIndex(controller, false, "Europe/Berlin");
      assertEquals(ZoneId.of("Europe/Berlin"), berlinResult.getTimezone());
      String berlinCell = renderedTimestampCell(span.getFinishedAt(), ZoneId.of("Europe/Berlin"));
      Cookie berlinCookie = new Cookie(TimeZones.COOKIE_NAME, "Europe/Berlin");
      assertTrue(
          mvc.get("/", MvcActions.cookie(berlinCookie)).body().contains(berlinCell),
          "Europe/Berlin cookie must render the timestamp in Berlin time");
      assertNotEquals(utcCell, berlinCell);
    }
  }

  /** Builds the table cell which the index page renders for a finished time in the given zone. */
  private static String renderedTimestampCell(long finishedAt, ZoneId zone) {
    return "<td class=\"min-width\">" + formatIn(finishedAt, zone) + "</td>";
  }

  /**
   * With a 50-row page size and 120 matching spans, following the next-page cursor walks 50/50/20
   * strictly descending by finishedAt with no gaps and no duplicates, and the cursor offer
   * disappears once a partial page is returned.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void keysetPaginationWalksNewestFirstWithoutGapsOrDuplicates(
      String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      IndexController controller = ctx.getBean(IndexController.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      cleanLogDataTables(jdbc);

      insertBulkSpans(jdbc, "ks" + dbCode, 120, 0, System.currentTimeMillis());

      Set<String> seen = new HashSet<>();
      Long olderThan = null;
      String olderSpan = null;
      long previousOldest = Long.MAX_VALUE;
      for (int pageIdx = 0; pageIdx < 3; pageIdx++) {
        SpansListDto page = queryIndex(controller, false, null, "50", olderThan, olderSpan);
        int expectedSize = pageIdx < 2 ? 50 : 20;
        assertEquals(expectedSize, page.getItems().size(), "page " + pageIdx + " size");
        assertEquals(
            pageIdx < 2,
            page.isHasMore(),
            "a full page must offer the next one, a partial page must not");

        long pageNewest = Long.MAX_VALUE;
        for (SpanRow span : page.getItems()) {
          long finishedAt = span.getFinishedAt();
          assertTrue(finishedAt < pageNewest, "rows must be strictly descending within a page");
          assertTrue(
              finishedAt < previousOldest, "rows must be strictly older than the previous page");
          pageNewest = finishedAt;
          assertTrue(seen.add(span.getId()), "no duplicates across pages");
        }

        SpanRow oldestShown = page.getItems().get(page.getItems().size() - 1);
        if (page.isHasMore()) {
          assertEquals(
              oldestShown.getFinishedAt(),
              page.getOlderThanFinishedAt(),
              "cursor must point at the oldest shown row");
          assertEquals(
              oldestShown.getId(),
              page.getOlderThanSpanId(),
              "cursor must carry the tie-break id of the oldest shown row");
          olderThan = page.getOlderThanFinishedAt();
          olderSpan = page.getOlderThanSpanId();
        } else {
          assertEquals(0, page.getOlderThanFinishedAt(), "no cursor on a partial page");
          assertNull(page.getOlderThanSpanId(), "no cursor on a partial page");
        }
        previousOldest = oldestShown.getFinishedAt();
      }
      assertEquals(120, seen.size(), "every span must be reachable across the pages");
    }
  }

  /**
   * Spans sharing the boundary millisecond are ordered and cut by id, so the cursor must return the
   * tied rows that missed the previous page; a plain older-than-timestamp predicate would silently
   * lose them.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void keysetCursorDoesNotSkipSpansSharingTheBoundaryFinishedAt(
      String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      IndexController controller = ctx.getBean(IndexController.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      cleanLogDataTables(jdbc);

      // 13 spans sharing one finishedAt (the newest) + 5 older spans with distinct timestamps:
      // with a 10-row page the first page is cut inside the tied group
      long base = System.currentTimeMillis();
      long tieTs = base + 100_000;
      insertBulkSpansAtSameTime(jdbc, "ti" + dbCode, 13, 0, tieTs);
      insertBulkSpansAtSameTime(jdbc, "ti" + dbCode, 5, 100, base);

      SpansListDto page1 = queryIndex(controller, false, null, "10", null, null);
      assertEquals(10, page1.getItems().size());
      assertTrue(page1.isHasMore());
      page1
          .getItems()
          .forEach(x -> assertEquals(tieTs, x.getFinishedAt(), "page 1 must be all tied rows"));

      SpansListDto page2 =
          queryIndex(
              controller,
              false,
              null,
              "10",
              page1.getOlderThanFinishedAt(),
              page1.getOlderThanSpanId());
      assertFalse(page2.isHasMore());
      // 3 remaining tied rows + all 5 older spans
      assertEquals(8, page2.getItems().size());
      Set<String> page2TiedIds = new HashSet<>();
      page2
          .getItems()
          .forEach(
              x -> {
                if (x.getFinishedAt() == tieTs) {
                  page2TiedIds.add(x.getId());
                }
              });
      assertEquals(
          Set.of("ti" + dbCode + "000000", "ti" + dbCode + "000001", "ti" + dbCode + "000002"),
          page2TiedIds,
          "the tied rows that missed page 1 must be returned, not skipped");

      Set<String> allIds = new HashSet<>();
      for (SpanRow item : page1.getItems()) {
        assertTrue(allIds.add(item.getId()), "no overlap");
      }
      for (SpanRow item : page2.getItems()) {
        assertTrue(allIds.add(item.getId()), "no overlap");
      }
      assertEquals(18, allIds.size(), "no row may be lost across the tie boundary");
    }
  }

  /**
   * The log-contents search scans at most as many newest matching spans as the user selected (the
   * {@code scan-limit} cookie): matches outside the window are skipped and the UI is told that the
   * window was hit; an unparsable cookie resolves to the default window.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void logContentsScanWindowIsUserSelectable(String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      IndexController controller = ctx.getBean(IndexController.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      cleanLogDataTables(jdbc);

      // The oldest matching span carries a needle: once enough newer spans exist, it falls out of
      // a narrow scan window and must not be reported
      persister.persist(
          event("lw" + dbCode + "1", "lw" + dbCode + "1", "old action", "rare-needle-old"));
      assertTrue(waitForSpanFlag(jdbc, "lw" + dbCode + "1", false));

      // 101 newer matching spans, a minute ahead of the persisted event so ordering never ties
      long bulkBase = System.currentTimeMillis() + 60_000;
      insertBulkSpans(jdbc, "lw" + dbCode, 101, 0, bulkBase);

      // Narrow window of 100: the scan hits the window (102 candidates), the old match stays
      // outside and must not be reported
      SpansListDto capped = queryIndexLogContains(controller, "rare-needle-old", "100");
      assertEquals(0, capped.getItems().size(), "match outside the window must be skipped");
      assertTrue(capped.isLogScanTruncated(), "hitting the window must be reported to the UI");

      // Widest window of 20000: all candidates fit, the old match is reported
      SpansListDto wide = queryIndexLogContainsUntil(controller, "rare-needle-old", 1, "20000");
      assertFalse(wide.isLogScanTruncated(), "the window was not hit");
      assertTrue(
          wide.getItems().stream().anyMatch(x -> x.getTraceId().equals("lw" + dbCode + "1")),
          "the old match must be found within the wide window");

      // Unparsable cookie falls back to the default window (1000): all 102 candidates fit
      SpansListDto fallback = queryIndexLogContains(controller, "rare-needle-old", "garbage");
      assertEquals(1, fallback.getItems().size());
      assertFalse(
          fallback.isLogScanTruncated(), "garbage cookie must resolve to the default window");
    }
  }

  /**
   * The log-contents search stops scanning as soon as a full page of matches is collected: even
   * with a much larger scan window it analyzes only as many candidates as needed to fill the page,
   * reports that count and points the keyset cursor behind the last analyzed trace, so the
   * following pages collect the remaining matches without duplicates.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void logContentsSearchStopsAtPageSizeMatches(String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      IndexController controller = ctx.getBean(IndexController.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      cleanLogDataTables(jdbc);

      // 5 traces, each carrying the needle; persisted in chronological order (monotonic event time)
      for (int i = 1; i <= 5; i++) {
        persister.persist(
            event("ls" + dbCode + i, "ls" + dbCode + i, "page-stop action", "needle-page-stop"));
      }
      for (int i = 1; i <= 5; i++) {
        assertTrue(waitForSpanFlag(jdbc, "ls" + dbCode + i, false));
      }
      // Wait until every log file became readable (deferred stream close), so the page-by-page
      // queries below see the same fully settled data
      assertEquals(
          5,
          queryIndexLogContainsUntil(controller, "needle-page-stop", 5, "1000", "1000")
              .getItems()
              .size());

      // Page of 2 matches out of 5: the scan must stop right after the 2nd matching trace even
      // though the window of 1000 candidates would allow scanning all of them
      SpansListDto page1 =
          queryIndexLogContains(controller, "needle-page-stop", "1000", "2", null, null);
      assertEquals(
          List.of("ls" + dbCode + "5", "ls" + dbCode + "4"),
          page1.getItems().stream().map(x -> x.getTraceId()).toList(),
          "the two newest matches must be displayed");
      assertEquals(2, page1.getLogScanScannedCount(), "the scan must stop once the page is full");
      assertFalse(page1.isLogScanTruncated(), "the window was not hit");
      assertTrue(page1.isHasMore(), "unscanned matching candidates remain");
      assertEquals("ls" + dbCode + "4", page1.getOlderThanSpanId());
      assertEquals(finishedAt(jdbc, "ls" + dbCode + "4"), page1.getOlderThanFinishedAt());

      SpansListDto page2 =
          queryIndexLogContains(
              controller,
              "needle-page-stop",
              "1000",
              "2",
              page1.getOlderThanFinishedAt(),
              page1.getOlderThanSpanId());
      assertEquals(
          List.of("ls" + dbCode + "3", "ls" + dbCode + "2"),
          page2.getItems().stream().map(x -> x.getTraceId()).toList());
      assertEquals(2, page2.getLogScanScannedCount());
      assertTrue(page2.isHasMore(), "one more matching candidate remains");

      SpansListDto page3 =
          queryIndexLogContains(
              controller,
              "needle-page-stop",
              "1000",
              "2",
              page2.getOlderThanFinishedAt(),
              page2.getOlderThanSpanId());
      assertEquals(
          List.of("ls" + dbCode + "1"),
          page3.getItems().stream().map(x -> x.getTraceId()).toList());
      assertEquals(1, page3.getLogScanScannedCount());
      assertFalse(page3.isHasMore(), "all matches were reported across the three pages");

      Set<String> allIds = new HashSet<>();
      Stream.of(page1, page2, page3)
          .flatMap(x -> x.getItems().stream())
          .map(x -> x.getTraceId())
          .forEach(x -> assertTrue(allIds.add(x), "no duplicates across pages"));
      assertEquals(5, allIds.size(), "every match must be collected across the three pages");
    }
  }

  /**
   * The log-contents search reports the time span it actually covered: the finishedAt bounds of the
   * analyzed traces, including the non-matching ones that are not displayed. When the scan window
   * is hit before a full page of matches is collected, the search is reported as truncated and the
   * keyset cursor points at the oldest analyzed trace (even a non-matching one), so the next page
   * continues the search behind it and finds the deeper matches.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void logContentsSearchReportsCoveredTimeSpan(String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      IndexController controller = ctx.getBean(IndexController.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      cleanLogDataTables(jdbc);

      // Three traces in chronological order: only the middle one carries the mid needle, the
      // oldest one carries the old needle
      persister.persist(
          event(
              "lc" + dbCode + "1",
              "lc" + dbCode + "1",
              "covered-old action",
              "needle-covered-old"));
      persister.persist(
          event(
              "lc" + dbCode + "2",
              "lc" + dbCode + "2",
              "covered-mid action",
              "needle-covered-mid"));
      persister.persist(
          event("lc" + dbCode + "3", "lc" + dbCode + "3", "covered-new action", "nothing special"));
      for (int i = 1; i <= 3; i++) {
        assertTrue(waitForSpanFlag(jdbc, "lc" + dbCode + i, false));
      }

      // Wide window: all three candidates get analyzed even though only the middle one matches;
      // the reported covered span must include the two non-matching boundary traces
      SpansListDto wide = queryIndexLogContainsUntil(controller, "needle-covered-mid", 1, "1000");
      assertEquals(1, wide.getItems().size());
      assertEquals(3, wide.getLogScanScannedCount(), "every candidate must be analyzed");
      assertEquals(
          formatIn(finishedAt(jdbc, "lc" + dbCode + "3"), TimeZones.DEFAULT_ZONE),
          wide.getLogScanYoungestFinishedAt(),
          "the newest analyzed trace is a non-matching one and must still be reported");
      assertEquals(
          formatIn(finishedAt(jdbc, "lc" + dbCode + "1"), TimeZones.DEFAULT_ZONE),
          wide.getLogScanOldestFinishedAt(),
          "the oldest analyzed trace is a non-matching one and must still be reported");
      assertFalse(wide.isLogScanTruncated());
      assertFalse(wide.isHasMore(), "the whole filtered set fits into the window");

      // Narrow window of 2: the oldest (matching) trace falls outside the analyzed window, the
      // search is reported as truncated, but the cursor points at the oldest analyzed
      // (non-matching) trace so the next page still finds the deeper match
      SpansListDto capped = queryIndexLogContains(controller, "needle-covered-old", "2");
      assertEquals(0, capped.getItems().size());
      assertEquals(2, capped.getLogScanScannedCount());
      assertTrue(capped.isLogScanTruncated());
      assertTrue(capped.isHasMore(), "older traces behind the window remain");
      assertEquals(
          formatIn(finishedAt(jdbc, "lc" + dbCode + "3"), TimeZones.DEFAULT_ZONE),
          capped.getLogScanYoungestFinishedAt());
      assertEquals(
          formatIn(finishedAt(jdbc, "lc" + dbCode + "2"), TimeZones.DEFAULT_ZONE),
          capped.getLogScanOldestFinishedAt(),
          "the oldest analyzed (non-matching) trace must bound the covered span");
      assertEquals("lc" + dbCode + "2", capped.getOlderThanSpanId());
      assertEquals(finishedAt(jdbc, "lc" + dbCode + "2"), capped.getOlderThanFinishedAt());

      // The next page continues strictly behind the oldest analyzed trace and finds the deeper
      // match that the truncated scan could not report
      SpansListDto nextPage =
          queryIndexLogContainsUntil(
              controller,
              "needle-covered-old",
              1,
              "1000",
              null,
              capped.getOlderThanFinishedAt(),
              capped.getOlderThanSpanId());
      assertEquals(1, nextPage.getItems().size());
      assertEquals("lc" + dbCode + "1", nextPage.getItems().get(0).getTraceId());
      assertEquals(1, nextPage.getLogScanScannedCount());
      assertFalse(nextPage.isLogScanTruncated());
      assertFalse(nextPage.isHasMore());
    }
  }

  /**
   * The page which watches a log-contents search arrives before the search ran: it carries no
   * trace, shows the lines of a running search and names the stream of the search, which carries
   * the filters of the page. A page which watches no search waits for the search as before.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void pageWatchingLogContentsSearchArrivesBeforeTheSearch(String db, String profile, String dbCode)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: a trace carrying the needle
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      IndexController controller = ctx.getBean(IndexController.class);
      cleanLogDataTables(jdbcTemplate(ctx));
      String traceId = "lp" + dbCode + "2";
      persister.persist(event(traceId, traceId, "watched action", "needle-watched"));
      assertEquals(
          1, queryIndexLogContainsUntil(controller, "needle-watched", 1, "1000").getItems().size());
      MvcActions mvc = MvcActions.renderingPages(controller);

      // WHEN: the page which watches the search under an id is requested
      SpansListDto watched = queryIndexLogContains(controller, "needle-watched", "1000", SEARCH_ID);

      // THEN: the page carries no trace and is marked as watching its search
      assertTrue(watched.isLogSearchInProgress(), "the page must watch its search");
      assertEquals(SEARCH_ID, watched.getSearchId());
      assertTrue(watched.getItems().isEmpty(), "the page must not wait for the search");
      assertEquals(0, watched.getLogScanScannedCount());
      // ...its lines tell that the search runs, and it names the stream of the search, which
      // carries the filters of the page, and the request which stops it
      mvc.get("/?log-contains=needle-watched&search-id=" + SEARCH_ID);
      String page = mvc.body();
      assertTrue(page.contains("data-search-id=\"" + SEARCH_ID + "\""), page);
      assertTrue(
          page.contains(
              "data-search-url=\"/api/log-searches/"
                  + SEARCH_ID
                  + "/progress?log-contains=needle-watched\""),
          page);
      assertTrue(page.contains("data-stop-url=\"/api/log-searches/" + SEARCH_ID + "\""), page);
      assertTrue(page.contains("Log contents are being searched."), page);
      assertTrue(page.contains("Stop search"), page);
      assertFalse(
          page.contains("/trace/" + traceId), "the page must not wait for the search: " + page);

      // AND: a page which watches no search waits for the search as before
      mvc.get("/?log-contains=needle-watched");
      assertTrue(mvc.body().contains("/trace/" + traceId));
    }
  }

  /**
   * The stream of a watched log-contents search carries how many traces were analyzed out of how
   * many at most, the rendered row of every trace the search finds, and ends with the lines which
   * complete the page. Reports which follow each other within the reporting interval are dropped.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void logContentsSearchStreamsProgressMatchesAndFinishedPageToTheWatchingPage(
      String db, String profile, String dbCode) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: three traces, only the middle one carrying the needle
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      IndexController controller = ctx.getBean(IndexController.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      cleanLogDataTables(jdbc);
      persister.persist(
          event(
              "lp" + dbCode + "1",
              "lp" + dbCode + "1",
              "progress-old action",
              "needle-progress-old"));
      persister.persist(
          event(
              "lp" + dbCode + "2",
              "lp" + dbCode + "2",
              "progress-mid action",
              "needle-progress-mid"));
      persister.persist(
          event(
              "lp" + dbCode + "3", "lp" + dbCode + "3", "progress-new action", "nothing special"));
      // The lines of the three traces are readable at once
      assertEquals(
          1,
          queryIndexLogContainsUntil(controller, "needle-progress-mid", 1, "1000")
              .getItems()
              .size());
      // Every read of stored log lines takes longer than the interval between two reports
      HoldableLogLinesIoService logLinesIoService =
          (HoldableLogLinesIoService) ctx.getBean(LogLinesIoService.class);
      logLinesIoService.setReadDelayMillis(
          LogSearchProgressRegistryImpl.PROGRESS_EVENT_INTERVAL_MILLIS + 20);
      MvcActions mvc = MvcActions.standalone(ctx.getBean(LogSearchProgressRestController.class));

      // WHEN: the page opens the stream of its search
      MvcActions.EventStream stream =
          mvc.openEventStream(
              "/api/log-searches/" + SEARCH_ID + "/progress?log-contains=needle-progress-mid");

      // THEN: the stream reports the start of the search and the traces it analyzed. The three
      // traces share one file shard, which is read once: the first candidate is reported after
      // the read, the match is reported with its own report, and the report of the last candidate
      // follows within the reporting interval and is dropped
      String events = awaitFinished(stream);
      assertTrue(
          events.contains(
              "\"message\":\"Log contents are being searched: at most 1000 traces will be analyzed.\""),
          events);
      assertTrue(
          events.contains(
              "\"message\":\"Log contents are being searched: 1 of at most 1000 traces analyzed, no matches found so far.\""),
          events);
      assertTrue(
          events.contains(
              "\"message\":\"Log contents are being searched: 2 of at most 1000 traces analyzed, 1 match found so far.\""),
          events);
      assertEquals(3, occurrences(events, "event:progress"), events);
      // ...the match as the rendered row of the page...
      assertEquals(1, occurrences(events, "event:match"), events);
      assertTrue(events.contains("data:<tr"), events);
      assertTrue(events.contains("/trace/lp" + dbCode + "2"), events);
      assertTrue(events.contains("progress-mid action"), events);
      // ...and, last, the lines which complete the page
      assertTrue(events.contains("Currently showing 1 traces spanning"), events);
      assertTrue(
          events.contains("Log contents were searched in 3 traces finished between"), events);
      assertTrue(events.contains("id=\\\"index-footer\\\""), events);
      assertEquals("no", stream.header("X-Accel-Buffering"), "a proxy must not buffer the stream");
      assertTrue(stream.header("Content-Type").startsWith("text/event-stream"), events);

      // AND: a search whose reports follow each other within the reporting interval sends only
      // the report of its start: reading traces without stored lines takes no time
      logLinesIoService.setReadDelayMillis(0);
      cleanLogDataTables(jdbc);
      insertBulkSpans(jdbc, "fq" + dbCode, 3, 0, System.currentTimeMillis());
      MvcActions.EventStream quickStream =
          mvc.openEventStream(
              "/api/log-searches/"
                  + SECOND_SEARCH_ID
                  + "/progress?log-contains=needle-nobody-wrote");
      String quickEvents = awaitFinished(quickStream);
      assertEquals(1, occurrences(quickEvents, "event:progress"), quickEvents);
      assertTrue(quickEvents.contains("Log contents were searched in 3 traces"), quickEvents);
    }
  }

  /**
   * The log-contents search stops as soon as the page which watches it goes away: once the browser
   * is gone, no further trace log file is read, and the stream ends without the lines of a page.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void logContentsSearchStopsWhenTheWatchingPageIsGone(String db, String profile, String dbCode)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: three traces without a log file, a page watching the search under its id, and the
      // first read of a trace log file held back
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      cleanLogDataTables(jdbc);
      insertBulkSpans(jdbc, "sg" + dbCode, 3, 0, System.currentTimeMillis());
      HoldableLogLinesIoService logLinesIoService =
          (HoldableLogLinesIoService) ctx.getBean(LogLinesIoService.class);
      logLinesIoService.resetReadCount();
      logLinesIoService.holdRead(1);
      MvcActions mvc = MvcActions.standalone(ctx.getBean(LogSearchProgressRestController.class));
      MvcActions.EventStream stream =
          mvc.openEventStream(
              "/api/log-searches/" + SEARCH_ID + "/progress?log-contains=needle-nobody-wrote");

      // WHEN: the browser goes away while the search is analyzing the first trace
      logLinesIoService.awaitReadHeld();
      String eventsWhenClosed = stream.events();
      stream.browserGoesAway();
      logLinesIoService.releaseRead();
      logLinesIoService.awaitReadsStable();

      // THEN: the search stopped right there instead of reading the two remaining trace log files
      assertEquals(
          1,
          logLinesIoService.readCount(),
          "only the trace analyzed when the browser went away may be read");
      assertTrue(
          eventsWhenClosed.contains("at most 1000 traces will be analyzed"),
          "the search must report its start: " + eventsWhenClosed);
      assertFalse(
          stream.events().contains("event:finished"),
          "the stream of a page which is gone must not carry the lines of a page");
    }
  }

  /**
   * "Stop search" makes the log-contents search stop in the trace it is reading, and the stream
   * still ends with the lines of the stopped page: the traces found until then, the lines which say
   * how far the search got, and the link to the next page, which continues the search under a new
   * id.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void stoppedLogContentsSearchEndsItsStreamWithTheLinesOfTheStoppedPage(
      String db, String profile, String dbCode) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      // GIVEN: the newest trace carrying the needle, three older traces without a log file, a
      // page watching the search under its id, and the second read of a trace log file held back
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      IndexController controller = ctx.getBean(IndexController.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      cleanLogDataTables(jdbc);
      persister.persist(
          event("ls" + dbCode + "1", "ls" + dbCode + "1", "stopped action", "needle-stopped"));
      insertBulkSpans(jdbc, "sg" + dbCode, 3, 0, System.currentTimeMillis() - 60_000);
      // The log file becomes readable with the deferred close of its stream
      assertEquals(
          1, queryIndexLogContainsUntil(controller, "needle-stopped", 1, "1000").getItems().size());
      HoldableLogLinesIoService logLinesIoService =
          (HoldableLogLinesIoService) ctx.getBean(LogLinesIoService.class);
      logLinesIoService.resetReadCount();
      logLinesIoService.holdRead(2);
      MvcActions mvc = MvcActions.standalone(ctx.getBean(LogSearchProgressRestController.class));
      MvcActions.EventStream stream =
          mvc.openEventStream(
              "/api/log-searches/" + SEARCH_ID + "/progress?log-contains=needle-stopped");

      // WHEN: the page stops the search while it is analyzing the second trace
      logLinesIoService.awaitReadHeld();
      mvc.delete("/api/log-searches/" + SEARCH_ID);
      assertEquals(200, mvc.status(), "the request which stops the search");
      logLinesIoService.releaseRead();

      // THEN: the search stopped right there instead of reading the two remaining traces
      String events = awaitFinished(stream);
      assertEquals(
          2, logLinesIoService.readCount(), "the stopped search must read no further trace");
      // ...and the stream ended with the trace found, the lines of the stopped page and the link
      // to the next page, which continues the search under a new id
      assertEquals(1, occurrences(events, "event:match"), events);
      assertTrue(events.contains("because the search was stopped"), events);
      assertTrue(events.contains("Log contents were searched in only"), events);
      assertTrue(Pattern.compile("search-id=[0-9a-f]{32}").matcher(events).find(), events);
    }
  }

  /** Waits until the stream carries the event which ends the search; returns what it received. */
  private static String awaitFinished(MvcActions.EventStream stream) throws Exception {
    long deadline = System.currentTimeMillis() + 10_000;
    String events = stream.events();
    while (!events.contains("event:finished") && System.currentTimeMillis() < deadline) {
      sleepQuietly();
      events = stream.events();
    }
    assertTrue(events.contains("event:finished"), "the search must end its stream: " + events);
    return events;
  }

  /** Counts how often the part occurs in the whole. */
  private static int occurrences(String whole, String part) {
    int ret = 0;
    for (int at = whole.indexOf(part); at >= 0; at = whole.indexOf(part, at + part.length())) {
      ret++;
    }
    return ret;
  }

  private static String formatIn(long epochMillis, ZoneId zone) {
    return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
        .format(Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDateTime());
  }

  private static void assertHeaderFields(String view) {
    assertTrue(view.contains("action:          "));
    assertTrue(view.contains("user ID:         "));
    assertTrue(view.contains("user IP:         "));
    assertTrue(view.contains("tenant ID:       "));
    assertTrue(view.contains("Started At:      "));
    assertTrue(view.contains("Finished At:     "));
    assertTrue(view.contains("node IP / Name:  "));
    assertTrue(view.contains("Service:         it-service"));
    assertTrue(view.contains("Service version: 1.0"));
    // header must precede the log lines
    assertTrue(view.indexOf("Finished At:") < view.indexOf("message"));
  }

  private static SpansListDto queryIndex(
      IndexController controller, boolean showNoTraceId, String timezoneCookie) {
    return queryIndex(controller, showNoTraceId, timezoneCookie, null, null, null);
  }

  /** Runs the index search with the given cookies and keyset cursor. */
  private static SpansListDto queryIndex(
      IndexController controller,
      boolean showNoTraceId,
      String timezoneCookie,
      String pageSizeCookie,
      Long olderThan,
      String olderSpan) {
    Model model = new ExtendedModelMap();
    controller.index(
        model,
        timezoneCookie,
        pageSizeCookie,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        false,
        false,
        showNoTraceId,
        null,
        olderThan,
        olderSpan,
        null);
    return (SpansListDto) model.getAttribute("result");
  }

  /** Runs the index search with the given tenant filter and no other filters. */
  private static SpansListDto queryIndexByTenant(IndexController controller, String tenant) {
    Model model = new ExtendedModelMap();
    controller.index(
        model, null, null, null, null, null, null, null, tenant, null, false, false, false, null,
        null, null, null);
    return (SpansListDto) model.getAttribute("result");
  }

  /** Runs the index search with the given log-contents filter and scan window, no other filters. */
  private static SpansListDto queryIndexLogContains(
      IndexController controller, String term, String scanLimitCookie) {
    return queryIndexLogContains(controller, term, scanLimitCookie, null, null, null);
  }

  /**
   * Runs the index search with the given log-contents filter and scan window, no other filters, as
   * the page watching the search under the given id requests it.
   */
  private static SpansListDto queryIndexLogContains(
      IndexController controller, String term, String scanLimitCookie, String searchId) {
    return queryIndexLogContains(controller, term, scanLimitCookie, null, null, null, searchId);
  }

  /**
   * Runs the index search with the given log-contents filter, scan window, page size and keyset
   * cursor.
   */
  private static SpansListDto queryIndexLogContains(
      IndexController controller,
      String term,
      String scanLimitCookie,
      String pageSizeCookie,
      Long olderThan,
      String olderSpan) {
    return queryIndexLogContains(
        controller, term, scanLimitCookie, pageSizeCookie, olderThan, olderSpan, null);
  }

  /**
   * Runs the index search with the given log-contents filter, scan window, page size and keyset
   * cursor, as the page watching the search under the given id requests it.
   */
  private static SpansListDto queryIndexLogContains(
      IndexController controller,
      String term,
      String scanLimitCookie,
      String pageSizeCookie,
      Long olderThan,
      String olderSpan,
      String searchId) {
    Model model = new ExtendedModelMap();
    controller.index(
        model,
        null,
        pageSizeCookie,
        scanLimitCookie,
        null,
        null,
        null,
        null,
        null,
        null,
        false,
        false,
        false,
        term,
        olderThan,
        olderSpan,
        searchId);
    return (SpansListDto) model.getAttribute("result");
  }

  /**
   * Polls the log-contents search until {@code expected} matches are readable, which the deferred
   * flush delays.
   */
  private static SpansListDto queryIndexLogContainsUntil(
      IndexController controller, String term, int expected, String scanLimitCookie) {
    return queryIndexLogContainsUntil(
        controller, term, expected, scanLimitCookie, null, null, null);
  }

  /**
   * Polls the log-contents search until {@code expected} matches are readable, which the deferred
   * flush delays.
   */
  private static SpansListDto queryIndexLogContainsUntil(
      IndexController controller,
      String term,
      int expected,
      String scanLimitCookie,
      String pageSizeCookie) {
    return queryIndexLogContainsUntil(
        controller, term, expected, scanLimitCookie, pageSizeCookie, null, null);
  }

  /**
   * Polls the log-contents search until {@code expected} matches are readable, which the deferred
   * flush delays.
   */
  private static SpansListDto queryIndexLogContainsUntil(
      IndexController controller,
      String term,
      int expected,
      String scanLimitCookie,
      String pageSizeCookie,
      Long olderThan,
      String olderSpan) {
    long deadline = System.currentTimeMillis() + 5_000;
    SpansListDto result = null;
    while (System.currentTimeMillis() < deadline) {
      result =
          queryIndexLogContains(
              controller, term, scanLimitCookie, pageSizeCookie, olderThan, olderSpan);
      if (result != null && result.getItems().size() == expected) {
        return result;
      }
      sleepQuietly();
    }
    throw new AssertionError(
        "expected " + expected + " matches for log-contains '" + term + "' within deadline");
  }

  /**
   * Bulk-inserts {@code count} root spans (ids starting at {@code firstIndex}) with strictly
   * increasing finishedAt (1s apart, starting at {@code baseMillis}) and no stored lines; each gets
   * a directory row naming the file shard of {@link #FILE_SHARD_DATE_OF_BULK_SPANS} with the number
   * of its id as the index.
   */
  private static void insertBulkSpans(
      JdbcTemplate jdbc, String idPrefix, int count, int firstIndex, long baseMillis) {
    List<Object[]> rows = new ArrayList<>(count);
    List<Object[]> blockRows = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      int n = firstIndex + i;
      String id = idPrefix + String.format("%06d", n);
      long ts = baseMillis + i * 1000L;
      rows.add(bulkSpanRow(id, ts));
      blockRows.add(bulkBlockRow(id, n));
    }
    insertSpanRows(jdbc, rows);
    insertBlockRows(jdbc, blockRows);
  }

  /**
   * Bulk-inserts {@code count} root spans (ids starting at {@code firstIndex}) sharing one
   * finishedAt and no stored lines; each gets a directory row naming the file shard of {@link
   * #FILE_SHARD_DATE_OF_BULK_SPANS} with the number of its id as the index.
   */
  private static void insertBulkSpansAtSameTime(
      JdbcTemplate jdbc, String idPrefix, int count, int firstIndex, long finishedAt) {
    List<Object[]> rows = new ArrayList<>(count);
    List<Object[]> blockRows = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      int n = firstIndex + i;
      String id = idPrefix + String.format("%06d", n);
      rows.add(bulkSpanRow(id, finishedAt));
      blockRows.add(bulkBlockRow(id, n));
    }
    insertSpanRows(jdbc, rows);
    insertBlockRows(jdbc, blockRows);
  }

  /**
   * Returns the values of one root span of the {@code bulk-service} service finished at {@code ts}.
   */
  private static Object[] bulkSpanRow(String id, long ts) {
    return new Object[] {id, null, id, ts, ts, "bulk-service", "1.0", Boolean.FALSE};
  }

  /**
   * Returns the values of one directory row which puts the trace in the file shard with index n.
   */
  private static Object[] bulkBlockRow(String traceId, int n) {
    return new Object[] {FILE_SHARD_DATE_OF_BULK_SPANS, n, 0L, 1, traceId};
  }

  private static void insertSpanRows(JdbcTemplate jdbc, List<Object[]> rows) {
    jdbc.batchUpdate(
        "INSERT INTO spans (id, parent_span_id, trace_id, started_at, finished_at,"
            + " service_name, service_version, has_exception) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        rows);
  }

  private static void insertBlockRows(JdbcTemplate jdbc, List<Object[]> rows) {
    jdbc.batchUpdate(
        "INSERT INTO file_shard_blocks (file_shard_date, file_shard_index, block_offset,"
            + " compressed_size, trace_id) VALUES (?, ?, ?, ?, ?)",
        rows);
  }

  /**
   * Polls rendering until the expected log line is readable (deferred stream close) or deadline.
   */
  private static String renderWhenReady(
      TraceController controller,
      String path,
      String expected,
      String recursive,
      String timezoneCookie)
      throws Exception {
    long deadline = System.currentTimeMillis() + 5_000;
    String ret = "";
    while (System.currentTimeMillis() < deadline) {
      ret = render(controller, path, recursive, timezoneCookie);
      if (ret.contains(expected)) {
        return ret;
      }
      sleepQuietly();
    }
    throw new AssertionError(
        "expected '" + expected + "' in " + path + " view within deadline, got: " + ret);
  }

  private static String render(
      TraceController controller, String path, String recursive, String timezoneCookie)
      throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    if (path.startsWith("/trace/")) {
      controller.getTraceRaw(path.substring("/trace/".length()), response, timezoneCookie);
    } else {
      controller.getSpanRaw(
          path.substring("/span/".length()),
          response,
          Boolean.parseBoolean(recursive),
          timezoneCookie);
    }
    response.flushBuffer();
    return response.getContentAsString();
  }

  private AnnotationConfigApplicationContext buildContext(String profile) {
    JdbcDatabaseContainer<?> container = "db-postgresql".equals(profile) ? POSTGRES : MARIADB;
    String jdbcUrl = container.getJdbcUrl();
    if ("db-mariadb".equals(profile)) {
      // The volume tests bulk-insert thousands of rows: without this the driver sends the batch
      // row by row, which is orders of magnitude slower
      jdbcUrl = jdbcUrl + "?rewriteBatchedStatements=true";
    }
    Map<String, Object> props = new HashMap<>();
    props.put("db.url", jdbcUrl);
    props.put("db.username", container.getUsername());
    props.put("db.password", container.getPassword());
    props.put("logdata.storage.base-path", lineFilesDir.toString());

    AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
    ctx.getEnvironment().setActiveProfiles(profile);
    ctx.getEnvironment()
        .getPropertySources()
        .addFirst(new MapPropertySource("integration-test", props));
    ctx.register(IndexControllerItConfig.class);
    ctx.refresh();
    return ctx;
  }

  /**
   * Provides a minimal production-faithful data-layer context, with the real dialect configuration,
   * the Liquibase schema, the same scaffolded services as {@code DataAccessConfig}, the persister
   * and {@link IndexController}.
   */
  @Configuration
  @Import({EasyCrudConfigPostgres.class, EasyCrudConfigMariaDB.class, TracesIndexConfig.class})
  static class IndexControllerItConfig {

    @Bean
    DataSource dataSource(
        @Value("${db.url}") String url,
        @Value("${db.username}") String username,
        @Value("${db.password}") String password) {
      return new PooledDataSource(url, username, password);
    }

    @Bean
    SpringLiquibase springLiquibase(DataSource dataSource) {
      SpringLiquibase ret = new SpringLiquibase();
      ret.setDataSource(dataSource);
      ret.setChangeLog("classpath:/db/changelog/db.changelog-master.yaml");
      return ret;
    }

    @Bean
    SpanRowService spanRowService(EasyCrudScaffold scaffold) {
      // Same wiring as the production DataAccessConfig.spanRowService
      return scaffold.fromService(
          SpanRowService.class, SpanRowService.TERM, "spans", new SpanRowParameterSourceBuilder());
    }

    @Bean
    PlatformTransactionManager transactionManager(DataSource dataSource) {
      return new DataSourceTransactionManager(dataSource);
    }

    @Bean
    SpanRowDao spanRowDao(DataSource dataSource, PlatformTransactionManager transactionManager) {
      return new SpanRowDaoImpl(
          dataSource, new SpanRowParameterSourceBuilder(), transactionManager);
    }

    @Bean
    ExceptionInstanceRowService exceptionInstanceRowService(EasyCrudScaffold scaffold) {
      return scaffold.fromService(
          ExceptionInstanceRowService.class,
          ExceptionInstanceRowService.TERM,
          "exception_instances");
    }

    @Bean
    ExceptionInstanceRowDao exceptionInstanceRowDao(
        DataSource dataSource, PlatformTransactionManager transactionManager) {
      return new ExceptionInstanceRowDaoImpl(dataSource, transactionManager);
    }

    @Bean
    ExceptionHashRowService exceptionHashRowService(EasyCrudScaffold scaffold) {
      return scaffold.fromService(
          ExceptionHashRowService.class, ExceptionHashRowService.TERM, "exception_hashes");
    }

    @Bean
    FileShardBlockRowService fileShardBlockRowService(EasyCrudScaffold scaffold) {
      // Same wiring as the production DataAccessConfig.fileShardBlockRowService
      return scaffold.fromService(
          FileShardBlockRowService.class, FileShardBlockRowService.TERM, "file_shard_blocks");
    }

    @Bean
    LogEventsRateCounter logEventsRateCounter() {
      return new LogEventsRateCounterImpl(System::currentTimeMillis);
    }

    /**
     * Is what the fragments of the index page are rendered against, see {@link TracesIndexConfig}.
     */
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

    @Bean
    LogSearchProgressRestController logSearchProgressRestController(
        LogSearchProgressRegistry logSearchProgressRegistry,
        TracesIndexService tracesIndexService) {
      return new LogSearchProgressRestController(logSearchProgressRegistry, tracesIndexService);
    }

    @Bean
    LogLinesIoService logLinesIoService(
        @Value("${logdata.storage.base-path}") String basePath,
        FileShardBlockRowService fileShardBlockRowService,
        DataSource dataSource) {
      return new HoldableLogLinesIoService(
          new LogLinesIoServiceShardFilesImpl(
              basePath,
              2,
              5L * 1024 * 1024,
              256 * 1024,
              Duration.ofSeconds(60),
              new FileShardBlockDirectoryImpl(
                  fileShardBlockRowService, new FileShardBlockRowDaoImpl(dataSource)),
              PersistedBytesCounter.NO_OP));
    }

    @Bean
    ExceptionHashCalculator exceptionHashCalculator() {
      return new ExceptionHashCalculatorImpl();
    }

    @Bean
    OwnCodePackageRowService ownCodePackageRowService(
        EasyCrudScaffold scaffold, ValidationContextFactory validationContextFactory) {
      // Same wiring as the production DataAccessConfig.ownCodePackageRowService
      return scaffold.fromService(
          OwnCodePackageRowService.class,
          OwnCodePackageRowService.TERM,
          "own_code_packages",
          new OwnCodePackageRowValidation(validationContextFactory));
    }

    @Bean
    OwnCodePackages ownCodePackages(OwnCodePackageRowService ownCodePackageRowService) {
      return new OwnCodePackagesImpl(
          ownCodePackageRowService, System::currentTimeMillis, OwnCodePackages.REFRESH_INTERVAL);
    }

    @Bean
    LogsPersistService logsPersistService(
        SpanRowService spanRowService,
        LogLinesIoService logLinesIoService,
        SpanRowDao spanRowDao,
        ExceptionHashRowService exceptionHashRowService,
        ExceptionInstanceRowService exceptionInstanceRowService,
        ExceptionInstanceRowDao exceptionInstanceRowDao,
        LogEventsRateCounter logEventsRateCounter,
        ExceptionHashCalculator exceptionHashCalculator,
        OwnCodePackages ownCodePackages) {
      return new LogsPersistServiceImpl(
          spanRowService,
          logLinesIoService,
          spanRowDao,
          exceptionHashRowService,
          exceptionInstanceRowService,
          exceptionInstanceRowDao,
          logEventsRateCounter,
          exceptionHashCalculator,
          ownCodePackages,
          LogsPersistListenerNoOpImpl.INSTANCE,
          2);
    }

    @Bean
    IndexController indexController(TracesIndexService tracesIndexService) {
      return new IndexController(tracesIndexService);
    }

    @Bean
    RawTraceRenderer rawTraceRenderer(
        SpanRowService spanRowService, LogLinesIoService logLinesIoService) {
      return new RawTraceRendererImpl(spanRowService, logLinesIoService);
    }

    @Bean
    TraceController traceController(
        SpanRowService spanRowService, RawTraceRenderer rawTraceRenderer) {
      return new TraceController(spanRowService, rawTraceRenderer);
    }
  }

  /**
   * The storage of the log lines as the tests of this class need it: a test can make every read of
   * stored log lines take a while, so that a search streams a report for every analyzed trace,
   * count the reads to check how far a search got, and hold back the next read to act while a
   * search is in the middle of reading. A read is either the lines of one trace or the lines of a
   * whole file shard, the two kinds the log-contents search reads.
   */
  static class HoldableLogLinesIoService implements LogLinesIoService {

    /** Holds how long the read count must stay the same until the reads of a search are over. */
    private static final long READS_STABLE_MILLIS = 500;

    private final LogLinesIoService delegate;

    /** Holds how long every read takes; a read takes no time unless a test says otherwise. */
    private volatile long readDelayMillis;

    /** Counts the reads of trace log files which started. */
    private final AtomicInteger readCount = new AtomicInteger();

    /** Stands for no read held back, see {@link #heldReadNumber}. */
    private static final int NO_HELD_READ = 0;

    /** Holds the number of the read which is held back, see {@link #holdRead(int)}. */
    private volatile int heldReadNumber = NO_HELD_READ;

    /** Counts down when the held read starts; set together with {@link #readReleased}. */
    private volatile CountDownLatch readStarted;

    /** Releases the held read; set together with {@link #readStarted}. */
    private volatile CountDownLatch readReleased;

    HoldableLogLinesIoService(LogLinesIoService delegate) {
      this.delegate = delegate;
    }

    /** Makes every read of a trace log file take the given time. */
    void setReadDelayMillis(long readDelayMillis) {
      this.readDelayMillis = readDelayMillis;
    }

    /** Starts counting the reads of trace log files anew. */
    void resetReadCount() {
      readCount.set(0);
    }

    /** Returns how many reads of trace log files started since the count was reset. */
    int readCount() {
      return readCount.get();
    }

    /**
     * Waits until no read of a trace log file started for {@link #READS_STABLE_MILLIS}, which tells
     * that a search is over or stopped.
     */
    void awaitReadsStable() {
      long deadline = System.currentTimeMillis() + 5_000;
      int countSeen = readCount();
      long seenAt = System.currentTimeMillis();
      while (System.currentTimeMillis() < deadline) {
        sleepQuietly();
        int count = readCount();
        if (count != countSeen) {
          countSeen = count;
          seenAt = System.currentTimeMillis();
        } else if (System.currentTimeMillis() - seenAt >= READS_STABLE_MILLIS) {
          return;
        }
      }
      throw new AssertionError("the reads of trace log files did not stop within deadline");
    }

    /**
     * Holds back the read of a trace log file with the given number, counted from one since the
     * count was last reset, until {@link #releaseRead()} lets it go.
     */
    void holdRead(int readNumber) {
      heldReadNumber = readNumber;
      readStarted = new CountDownLatch(1);
      readReleased = new CountDownLatch(1);
    }

    /** Waits until the held read starts. */
    void awaitReadHeld() {
      try {
        assertTrue(
            readStarted.await(5, TimeUnit.SECONDS), "the search did not start the read held back");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new RuntimeException(e);
      }
    }

    /** Lets the held read go. */
    void releaseRead() {
      readReleased.countDown();
    }

    @Override
    public void pump(String traceId, Function<LogEventData, Boolean> consumer) {
      awaitReadIfHeld();
      delegate.pump(traceId, consumer);
    }

    @Override
    public void pumpFileShardJson(FileShard fileShard, Function<String, Boolean> consumer) {
      awaitReadIfHeld();
      delegate.pumpFileShardJson(fileShard, consumer);
    }

    /**
     * Counts a read of stored log lines, makes it take its time and holds it back if it is the one.
     */
    private void awaitReadIfHeld() {
      int number = readCount.incrementAndGet();
      awaitReadDelay();
      if (number == heldReadNumber) {
        heldReadNumber = NO_HELD_READ;
        readStarted.countDown();
        awaitRelease();
      }
    }

    private void awaitReadDelay() {
      try {
        Thread.sleep(readDelayMillis);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new RuntimeException(e);
      }
    }

    private void awaitRelease() {
      try {
        readReleased.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }

    @Override
    public void persistLogEvent(LogEventData dto) {
      delegate.persistLogEvent(dto);
    }

    @Override
    public void persistLogEvents(Collection<LogEventData> events) {
      delegate.persistLogEvents(events);
    }

    @Override
    public long deleteFileShard(FileShard fileShard) {
      return delegate.deleteFileShard(fileShard);
    }

    @Override
    public boolean isFileShardOpen(FileShard fileShard) {
      return delegate.isFileShardOpen(fileShard);
    }

    @Override
    public List<LocalDate> findFileShardDates() {
      return delegate.findFileShardDates();
    }

    @Override
    public List<FileShard> findFileShards(LocalDate date) {
      return delegate.findFileShards(date);
    }

    @Override
    public Map<String, List<FileShard>> findFileShardsOfTraces(Collection<String> traceIds) {
      return delegate.findFileShardsOfTraces(traceIds);
    }

    @Override
    public void pumpJson(String traceId, Function<String, Boolean> consumer) {
      delegate.pumpJson(traceId, consumer);
    }

    @Override
    public void deleteAll() {
      delegate.deleteAll();
    }

    @Override
    public void close() {
      delegate.close();
    }
  }

  private static JdbcTemplate jdbcTemplate(AnnotationConfigApplicationContext ctx) {
    return new JdbcTemplate(ctx.getBean(DataSource.class));
  }

  /**
   * Implements a minimal LIFO connection pool. Mirrors how a production pool (e.g. Hikari) reuses
   * the most-recently-returned connection: SummerB's scaffolded SQL queries ({@code @SqlQuery}
   * methods) and plain statement execution assume pooled connections; a non-pooled datasource makes
   * every statement pay the full connection setup cost.
   */
  static class PooledDataSource implements DataSource {
    private final String url;
    private final String username;
    private final String password;
    private final Deque<Connection> idle = new ArrayDeque<>();

    PooledDataSource(String url, String username, String password) {
      this.url = url;
      this.username = username;
      this.password = password;
    }

    @Override
    public Connection getConnection() throws SQLException {
      Connection taken = idle.poll();
      while (taken != null) {
        try {
          if (!taken.isClosed()) {
            break;
          }
        } catch (SQLException e) {
          // treat as closed and drop
        }
        taken = idle.poll();
      }
      if (taken == null) {
        taken = DriverManager.getConnection(url, username, password);
      }
      final Connection physical = taken;
      return (Connection)
          Proxy.newProxyInstance(
              getClass().getClassLoader(),
              new Class<?>[] {Connection.class},
              (proxy, method, args) -> pooledInvoke(physical, idle, method, args));
    }

    /**
     * Intercepts {@code close()} of a pooled connection so that the connection returns to the pool
     * instead of being closed; every other call goes to the physical connection.
     */
    private static Object pooledInvoke(
        Connection physical, Deque<Connection> idle, Method method, Object[] args)
        throws Throwable {
      if (method.getName().equals("close")) {
        synchronized (idle) {
          if (!idle.contains(physical)) {
            idle.push(physical);
          }
        }
        return null;
      }
      try {
        return method.invoke(physical, args);
      } catch (InvocationTargetException e) {
        throw e.getCause();
      }
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
      return getConnection();
    }

    @Override
    public java.io.PrintWriter getLogWriter() {
      return null;
    }

    @Override
    public void setLogWriter(java.io.PrintWriter out) {}

    @Override
    public void setLoginTimeout(int seconds) {}

    @Override
    public int getLoginTimeout() {
      return 0;
    }

    @Override
    public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
      throw new SQLFeatureNotSupportedException();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
      return iface.cast(this);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
      return iface.isInstance(this);
    }
  }

  /**
   * The JDBC containers are shared across all invocations of this test class, so every method
   * starts from a clean state to keep assertions about list sizes and rendered views hermetic.
   */
  private static void cleanLogDataTables(JdbcTemplate jdbc) {
    jdbc.update("DELETE FROM spans");
    jdbc.update("DELETE FROM exception_instances");
    jdbc.update("DELETE FROM exception_hashes");
    jdbc.update("DELETE FROM file_shard_blocks");
  }

  private static Boolean readSpanFlag(JdbcTemplate jdbc, String spanId) {
    return jdbc.queryForObject("SELECT no_trace_id FROM spans WHERE id = ?", Boolean.class, spanId);
  }

  private static String readSpanTenant(JdbcTemplate jdbc, String spanId) {
    return jdbc.queryForObject("SELECT tenant_id FROM spans WHERE id = ?", String.class, spanId);
  }

  private static String readSpanColumn(JdbcTemplate jdbc, String spanId, String column) {
    return jdbc.queryForObject(
        "SELECT " + column + " FROM spans WHERE id = ?", String.class, spanId);
  }

  /** Reads the span's {@code finished_at} millis, mirroring the keyset cursor values. */
  private static long finishedAt(JdbcTemplate jdbc, String spanId) {
    return jdbc.queryForObject("SELECT finished_at FROM spans WHERE id = ?", Long.class, spanId);
  }

  /** Polls until the span's flag equals {@code expected} (deferred UPDATE flush) or deadline. */
  private static boolean waitForSpanFlag(JdbcTemplate jdbc, String spanId, boolean expected) {
    long deadline = System.currentTimeMillis() + spanFlushDeadlineMillis();
    while (System.currentTimeMillis() < deadline) {
      Boolean actual = readSpanFlag(jdbc, spanId);
      if (actual != null && actual == expected) {
        return true;
      }
      sleepQuietly();
    }
    return readSpanFlag(jdbc, spanId) == expected;
  }

  /** Polls until the span's finishedAt reaches {@code expected} (deferred UPDATE flush). */
  private static void waitUntilSpanFinishedAt(JdbcTemplate jdbc, String spanId, long expected) {
    long deadline = System.currentTimeMillis() + spanFlushDeadlineMillis();
    while (System.currentTimeMillis() < deadline) {
      Long finishedAt =
          jdbc.queryForObject("SELECT finished_at FROM spans WHERE id = ?", Long.class, spanId);
      if (finishedAt != null && finishedAt >= expected) {
        return;
      }
      sleepQuietly();
    }
    throw new AssertionError(
        "deferred span UPDATE for " + spanId + " did not flush within deadline");
  }

  private static long spanFlushDeadlineMillis() {
    return SPAN_FLUSH_MAX_AGE.toMillis() + SPAN_FLUSH_POLLING.toMillis() + 4_000;
  }

  private static void sleepQuietly() {
    try {
      Thread.sleep(100);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new RuntimeException(e);
    }
  }

  /**
   * Holds a monotonic event time, so follow-up events are always newer than the ones before them.
   */
  private static long eventTime = System.currentTimeMillis();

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

  private static ExceptionDescription exception(
      String exceptionClass, String message, StackTraceRow... stackTrace) {
    ExceptionDescription ret = new ExceptionDescription();
    ret.setExceptionClass(exceptionClass);
    ret.setMessage(message);
    ret.setStackTrace(stackTrace);
    return ret;
  }

  private static StackTraceRow frame(
      String className, String methodName, String fileName, int lineNumber) {
    StackTraceRow ret = new StackTraceRow();
    ret.setClassName(className);
    ret.setMethodName(methodName);
    ret.setFileName(fileName);
    ret.setLineNumber(lineNumber);
    return ret;
  }
}
