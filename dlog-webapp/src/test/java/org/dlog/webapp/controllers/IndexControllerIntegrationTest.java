package org.dlog.webapp.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.dlog.shared.Actions;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.config.EasyCrudConfigMariaDB;
import org.dlog.webapp.config.EasyCrudConfigPostgres;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.dao.SpanRowDao;
import org.dlog.webapp.db.dao.SpanRowDaoImpl;
import org.dlog.webapp.db.dao.SpanRowParameterSourceBuilder;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.impl.LogLinesIoServiceFileBasedImpl;
import org.dlog.webapp.logs_persister.impl.LogsPersistServiceImpl;
import org.dlog.webapp.metrics.LogEventsRateCounter;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.ui.Model;
import org.summerb.easycrud.scaffold.EasyCrudScaffold;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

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
 * configurations and Liquibase schema (which also exercises the 002 migration). Span updates are
 * deferred by the persister, so DB assertions poll until the deferred flush happens.
 *
 * <p>The class is skipped automatically when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class IndexControllerIntegrationTest {

  private static final Duration DEFERRED_CLOSE_MAX_AGE = Duration.ofMillis(200);
  private static final Duration DEFERRED_CLOSE_POLLING = Duration.ofMillis(200);
  private static final Duration SPAN_FLUSH_MAX_AGE = Duration.ofSeconds(2);
  private static final Duration SPAN_FLUSH_POLLING = Duration.ofSeconds(2);
  private static final String DB_PASSWORD = "dlog-it-password";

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
      SpansResponseDto defaultResult = queryIndex(controller, false, null);
      assertEquals(1, defaultResult.getTotalResults(), "marked span must be hidden by default");
      assertEquals(
          List.of(normalTrace),
          defaultResult.getItems().stream().map(x -> x.getRow().getTraceId()).toList());

      // Filter on: both spans are listed (list is ordered by finishedAt desc, compare unordered)
      SpansResponseDto filteredResult = queryIndex(controller, true, null);
      assertEquals(2, filteredResult.getTotalResults(), "filter must reveal the marked span");
      assertEquals(
          Set.of(normalTrace, markedTrace),
          Set.copyOf(
              filteredResult.getItems().stream().map(x -> x.getRow().getTraceId()).toList()));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceAndSpanViewsRenderSpanRowHeaders(String db, String profile, String dbCode)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      IndexController controller = ctx.getBean(IndexController.class);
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
   * The timestamp of the index listing is rendered in the timezone of the {@code timezone} cookie:
   * absent cookie means UTC (the default), {@code Europe/Berlin} cookie shifts the rendering by the
   * Berlin offset.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void indexTimestampsRenderInTimezoneFromCookie(String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      IndexController controller = ctx.getBean(IndexController.class);
      cleanLogDataTables(jdbcTemplate(ctx));

      persister.persist(event("tz" + dbCode + "1", "tz" + dbCode + "1", "tz action", "hey"));

      // No cookie: default UTC is reported and used for rendering
      SpansResponseDto utcResult = queryIndex(controller, false, null);
      assertEquals(TimeZones.DEFAULT_ZONE, utcResult.getTimezone(), "no cookie must mean UTC");
      SpanDto utcDto = utcResult.getItems().get(0);
      assertEquals(
          formatIn(utcDto.getRow().getFinishedAt(), TimeZones.DEFAULT_ZONE),
          utcDto.getTimestamp(),
          "no cookie must render the timestamp in UTC");

      // Europe/Berlin cookie: reported zone and rendering follow the cookie
      SpansResponseDto berlinResult = queryIndex(controller, false, "Europe/Berlin");
      assertEquals(ZoneId.of("Europe/Berlin"), berlinResult.getTimezone());
      SpanDto berlinDto = berlinResult.getItems().get(0);
      assertEquals(
          formatIn(berlinDto.getRow().getFinishedAt(), ZoneId.of("Europe/Berlin")),
          berlinDto.getTimestamp(),
          "Europe/Berlin cookie must render the timestamp in Berlin time");
      assertNotEquals(utcDto.getTimestamp(), berlinDto.getTimestamp());
    }
  }

  private static String formatIn(long epochMillis, ZoneId zone) {
    return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
        .format(Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDateTime());
  }

  private static void assertHeaderFields(String view) {
    assertTrue(view.contains("action:          "));
    assertTrue(view.contains("user ID:         "));
    assertTrue(view.contains("user IP:         "));
    assertTrue(view.contains("Started At:      "));
    assertTrue(view.contains("Finished At:     "));
    assertTrue(view.contains("node IP / Name:  "));
    assertTrue(view.contains("Service:         it-service"));
    assertTrue(view.contains("Service version: 1.0"));
    // header must precede the log lines
    assertTrue(view.indexOf("Finished At:") < view.indexOf("message"));
  }

  private static SpansResponseDto queryIndex(
      IndexController controller, boolean showNoTraceId, String timezoneCookie) {
    Model model = new ExtendedModelMap();
    controller.index(
        model,
        timezoneCookie,
        null,
        null,
        null,
        null,
        null,
        false,
        false,
        showNoTraceId,
        null,
        null,
        null);
    return (SpansResponseDto) model.getAttribute("result");
  }

  /**
   * Polls rendering until the expected log line is readable (deferred stream close) or deadline.
   */
  private static String renderWhenReady(
      IndexController controller,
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
      IndexController controller, String path, String recursive, String timezoneCookie)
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
    Map<String, Object> props = new HashMap<>();
    props.put("db.url", container.getJdbcUrl());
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
   * Minimal production-faithful data-layer context: the real dialect configuration plus Liquibase
   * schema (running all changesets, including the 002 one), the same scaffolded services as {@code
   * ServicesConfig}, the persister and {@link IndexController}.
   */
  @Configuration
  @Import({EasyCrudConfigPostgres.class, EasyCrudConfigMariaDB.class})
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
      return scaffold.fromService(
          SpanRowService.class, SpanRowService.TERM, "spans", new SpanRowParameterSourceBuilder());
    }

    @Bean
    SpanRowDao spanRowDao(DataSource dataSource) {
      return new SpanRowDaoImpl(dataSource, new SpanRowParameterSourceBuilder());
    }

    @Bean
    ExceptionInstanceRowService exceptionInstanceRowService(EasyCrudScaffold scaffold) {
      return scaffold.fromService(
          ExceptionInstanceRowService.class,
          ExceptionInstanceRowService.TERM,
          "exception_instances");
    }

    @Bean
    ExceptionHashRowService exceptionHashRowService(EasyCrudScaffold scaffold) {
      return scaffold.fromService(
          ExceptionHashRowService.class, ExceptionHashRowService.TERM, "exception_hashes");
    }

    @Bean
    LogEventsRateCounter logEventsRateCounter() {
      return new LogEventsRateCounter(System::currentTimeMillis);
    }

    @Bean
    LogLinesIoService logLinesIoService(@Value("${logdata.storage.base-path}") String basePath) {
      return new LogLinesIoServiceFileBasedImpl(
          basePath, 2, DEFERRED_CLOSE_MAX_AGE, DEFERRED_CLOSE_POLLING);
    }

    @Bean
    LogsPersistService logsPersistService(
        SpanRowService spanRowService,
        LogLinesIoService logLinesIoService,
        SpanRowDao spanRowDao,
        ExceptionHashRowService exceptionHashRowService,
        ExceptionInstanceRowService exceptionInstanceRowService,
        LogEventsRateCounter logEventsRateCounter) {
      return new LogsPersistServiceImpl(
          spanRowService,
          logLinesIoService,
          spanRowDao,
          exceptionHashRowService,
          exceptionInstanceRowService,
          logEventsRateCounter,
          2);
    }

    @Bean
    IndexController indexController(
        SpanRowService spanRowService, LogLinesIoService logLinesIoService) {
      return new IndexController(spanRowService, logLinesIoService);
    }
  }

  private static JdbcTemplate jdbcTemplate(AnnotationConfigApplicationContext ctx) {
    return new JdbcTemplate(ctx.getBean(DataSource.class));
  }

  /**
   * Minimal LIFO connection pool. Mirrors how a production pool (e.g. Hikari) reuses the
   * most-recently-returned connection: SummerB's MySQL/MariaDB paged select reports the total row
   * count via {@code SELECT FOUND_ROWS()}, which is only meaningful on the same connection that ran
   * the paged select, so a non-pooled datasource makes pagination totals garbage.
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
              (proxy, method, args) -> {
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
              });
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
  }

  private static Boolean readSpanFlag(JdbcTemplate jdbc, String spanId) {
    return jdbc.queryForObject("SELECT no_trace_id FROM spans WHERE id = ?", Boolean.class, spanId);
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

  /** Monotonic event time so follow-up events are always newer than the ones before them. */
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
}
