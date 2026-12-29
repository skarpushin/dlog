package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.LogsIndexTestContext;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Checks on the real schema, for both supported databases, that {@link LogsPersistServiceImpl}
 * persists the events of one batch with as few statements as possible without letting one event
 * fail another: a batch looks up and inserts the span rows of its new spans with one statement per
 * kind, a span which the cache knows is neither looked up nor inserted again, the postponed
 * refreshes which fall due together are written with one statement batch, and an event which cannot
 * be stored fails alone.
 *
 * <p>The context of a test has one persistence shard, so that one call hands over one batch, and
 * its data source is wrapped into a proxy which counts the statements which run on it; the test
 * reads the counter as the {@link SqlStatements} bean of its context.
 */
@Testcontainers(disabledWithoutDocker = true)
class LogsPersistServiceImplBatchingIntegrationTest {

  private static final Duration FLUSH_TIMEOUT = Duration.ofSeconds(10);

  private static final Instant EVENT_TIME = Instant.parse("2026-12-29T10:00:00Z");

  /** Names the exception class whose registration the context of every test fails on purpose. */
  private static final String UNREGISTRABLE_EXCEPTION = "com.acme.UnregistrableException";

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
  void batchOfNewSpansCostsOneLookupAndOneInsert(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      SqlStatements statements = ctx.getBean(SqlStatements.class);
      JdbcTemplate jdbc = LogsIndexTestContext.jdbcTemplate(ctx);

      // GIVEN no span row is stored
      assertEquals(0, countRows(jdbc, "spans"));

      // WHEN four short traces arrive with one batch
      persister.persistAll(eventsOfNewSpans(4));

      // THEN the batch read its spans with one query and inserted them with one statement batch
      // which holds every row, and it refreshed no row, because a new row has nothing to refresh
      assertEquals(1, statements.executionCount("SELECT * FROM spans"), statements.toString());
      assertEquals(1, statements.executionCount("INSERT INTO spans"), statements.toString());
      assertEquals(4, statements.addedRowCount("INSERT INTO spans"), statements.toString());
      assertEquals(0, statements.executionCount("UPDATE spans"), statements.toString());

      // and the traces are stored completely
      assertEquals(List.of("t1", "t2", "t3", "t4"), traceIds(jdbc, "spans"));
      assertEquals(List.of("event 1"), lines(ctx, "t1"));
      assertEquals(List.of("event 1"), lines(ctx, "t4"));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void spanKnownToTheCacheIsNeitherLookedUpNorInsertedAgain(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      SqlStatements statements = ctx.getBean(SqlStatements.class);
      JdbcTemplate jdbc = LogsIndexTestContext.jdbcTemplate(ctx);
      // GIVEN two spans which the first batch created
      persister.persistAll(eventsOfNewSpans(2));
      statements.reset();

      // WHEN another event of each span arrives with the next batch
      persister.persistAll(List.of(event("t1", "s1", 2), event("t2", "s2", 2)));

      // THEN both events are stored, and the batch neither read a span row nor wrote one
      assertEquals(0, statements.executionCount("SELECT * FROM spans"), statements.toString());
      assertEquals(0, statements.executionCount("INSERT INTO spans"), statements.toString());
      assertEquals(List.of("event 1", "event 2"), lines(ctx, "t1"));
      assertEquals(List.of("event 1", "event 2"), lines(ctx, "t2"));
      assertEquals(2, countRows(jdbc, "spans"), "the spans must not be inserted twice");
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void refreshesWhichFallDueTogetherAreWrittenWithOneStatementBatch(String db, String profile)
      throws InterruptedException {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      SqlStatements statements = ctx.getBean(SqlStatements.class);
      JdbcTemplate jdbc = LogsIndexTestContext.jdbcTemplate(ctx);
      // GIVEN three spans with two events each, so that the refresh of each row is postponed
      List<LogEventData> events = new ArrayList<>();
      for (int i = 1; i <= 3; i++) {
        events.add(event("t" + i, "s" + i, 1));
        events.add(event("t" + i, "s" + i, 2));
      }
      persister.persistAll(events);
      statements.reset();

      // WHEN the postponed refreshes fall due
      awaitExecutions(statements, "UPDATE spans", 1);

      // THEN the three rows were written with one statement batch, which carries the latest event
      assertEquals(1, statements.executionCount("UPDATE spans"), statements.toString());
      assertEquals(3, statements.addedRowCount("UPDATE spans"), statements.toString());
      assertFinishedAtEqualsSecondEvent(jdbc);
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void eventWhichCannotBeStoredFailsAlone(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      JdbcTemplate jdbc = LogsIndexTestContext.jdbcTemplate(ctx);
      // GIVEN a batch with an event whose span id is too long for the database, between two good
      // ones
      List<LogEventData> batch =
          List.of(event("t1", "s1", 1), event("t2", "span-id-too-long", 1), event("t3", "s3", 1));

      // WHEN the batch is persisted
      assertDoesNotThrow(() -> persister.persistAll(batch));

      // THEN the good events are stored completely, and the failing one left no row and no line
      assertEquals(List.of("t1", "t3"), traceIds(jdbc, "spans"));
      assertEquals(List.of("event 1"), lines(ctx, "t1"));
      assertEquals(List.of("event 1"), lines(ctx, "t3"));
      assertEquals(List.of(), lines(ctx, "t2"));

      // and persisted on its own, its failure reaches the caller
      assertThrows(
          RuntimeException.class, () -> persister.persist(event("t4", "span-id-too-long", 1)));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void exceptionWhichCannotBeRegisteredFailsOnlyItsOwnEvent(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      SqlStatements statements = ctx.getBean(SqlStatements.class);
      JdbcTemplate jdbc = LogsIndexTestContext.jdbcTemplate(ctx);

      // GIVEN no exception hash is registered
      assertEquals(0, countRows(jdbc, "exception_hashes"));

      // WHEN a batch holds three events with three exceptions, the middle one of which cannot be
      // registered
      persister.persistAll(
          List.of(
              exceptionEvent("t1", "s1", "java.lang.IllegalStateException"),
              exceptionEvent("t2", "s2", UNREGISTRABLE_EXCEPTION),
              exceptionEvent("t3", "s3", "java.lang.IllegalArgumentException")));

      // THEN the hashes were looked up with one query, and the instances of the two persistable
      // events were inserted with one statement batch
      assertEquals(
          1,
          statements.executionCount("SELECT * FROM exception_hashes WHERE exception_hash IN"),
          statements.toString());
      assertEquals(
          1, statements.executionCount("INSERT INTO exception_instances"), statements.toString());
      assertEquals(
          2, statements.addedRowCount("INSERT INTO exception_instances"), statements.toString());

      // and the event of the exception is the only one which is not stored completely
      assertEquals(List.of("t1", "t3"), traceIds(jdbc, "spans"));
      assertEquals(List.of("t1", "t3"), traceIds(jdbc, "exception_instances"));
      assertEquals(2, countRows(jdbc, "exception_hashes"));
      assertEquals(List.of("exception java.lang.IllegalStateException"), lines(ctx, "t1"));
      assertEquals(List.of("exception java.lang.IllegalArgumentException"), lines(ctx, "t3"));
      assertEquals(List.of(), lines(ctx, "t2"));
    }
  }

  /**
   * Builds the application context of the given database on an empty logs index, with one shard.
   */
  private AnnotationConfigApplicationContext emptyIndex(String profile) {
    AnnotationConfigApplicationContext ctx =
        logsIndex.buildContext(
            profile,
            basePath.toString(),
            Map.of("logs-persist.shards", 1),
            ObservationConfig.class);
    LogsIndexTestContext.deleteStoredRows(ctx);
    ctx.getBean(SqlStatements.class).reset();
    return ctx;
  }

  /** Returns one event for each of the given number of short traces, each a span of its own. */
  private static List<LogEventData> eventsOfNewSpans(int count) {
    List<LogEventData> ret = new ArrayList<>();
    for (int i = 1; i <= count; i++) {
      ret.add(event("t" + i, "s" + i, 1));
    }
    return ret;
  }

  /**
   * Returns an event of the given trace and span, the given number of seconds after the fixed time.
   */
  private static LogEventData event(String traceId, String spanId, int seconds) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(traceId);
    ret.setSpanId(spanId);
    ret.setTimeStamp(EVENT_TIME.plusSeconds(seconds).toEpochMilli());
    ret.setMessage("event " + seconds);
    ret.setSeverity("INFO");
    ret.setThread("it-thread");
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");
    return ret;
  }

  /**
   * Returns an event of the given trace and span which carries one exception of the given class.
   */
  private static LogEventData exceptionEvent(String traceId, String spanId, String exceptionClass) {
    LogEventData ret = event(traceId, spanId, 1);
    ret.setMessage("exception " + exceptionClass);
    ret.setSeverity("ERROR");
    StackTraceRow frame = new StackTraceRow();
    frame.setClassName(exceptionClass);
    frame.setMethodName("explode");
    frame.setFileName("Exploding.java");
    frame.setLineNumber(42);
    ExceptionDescription exception = new ExceptionDescription();
    exception.setExceptionClass(exceptionClass);
    exception.setMessage("boom");
    exception.setStackTrace(new StackTraceRow[] {frame});
    ret.setExceptionsChain(new ExceptionDescription[] {exception});
    return ret;
  }

  /** Returns the messages of the stored lines of the given trace, in their stored order. */
  private static List<String> lines(AnnotationConfigApplicationContext ctx, String traceId) {
    List<String> ret = new ArrayList<>();
    ctx.getBean(LogLinesIoService.class)
        .pump(
            traceId,
            event -> {
              ret.add(event.getMessage());
              return true;
            });
    return ret;
  }

  /** Waits until the given number of statements which start with the given SQL has run. */
  private static void awaitExecutions(SqlStatements statements, String sqlPrefix, int expected)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + FLUSH_TIMEOUT.toMillis();
    while (statements.executionCount(sqlPrefix) < expected
        && System.currentTimeMillis() < deadline) {
      Thread.sleep(25);
    }
  }

  /**
   * Checks that every span row holds the time of the second event as its end, waiting for the
   * postponed writes to be committed.
   */
  private static void assertFinishedAtEqualsSecondEvent(JdbcTemplate jdbc)
      throws InterruptedException {
    long expected = EVENT_TIME.plusSeconds(2).toEpochMilli();
    long deadline = System.currentTimeMillis() + FLUSH_TIMEOUT.toMillis();
    for (int written = 0;
        written < 3 && System.currentTimeMillis() < deadline;
        written = countSpanRowsEndingAt(jdbc, expected)) {
      Thread.sleep(25);
    }
    assertEquals(
        3, countSpanRowsEndingAt(jdbc, expected), "every span row must end with its second event");
  }

  private static int countSpanRowsEndingAt(JdbcTemplate jdbc, long finishedAt) {
    return jdbc.queryForObject(
        """
            SELECT COUNT(*)
            FROM spans
            WHERE finished_at = ?
            """,
        Integer.class,
        finishedAt);
  }

  private static List<String> traceIds(JdbcTemplate jdbc, String table) {
    return jdbc.queryForList(
        """
            SELECT DISTINCT trace_id
            FROM %s
            ORDER BY trace_id
            """
            .formatted(table),
        String.class);
  }

  private static int countRows(JdbcTemplate jdbc, String table) {
    return jdbc.queryForObject(
        """
            SELECT COUNT(*)
            FROM %s
            """.formatted(table),
        Integer.class);
  }

  /** Returns the service with a registration which fails for the exception of the test. */
  private static ExceptionHashRowService withFailingRegistration(ExceptionHashRowService service) {
    return (ExceptionHashRowService)
        Proxy.newProxyInstance(
            ExceptionHashRowService.class.getClassLoader(),
            new Class<?>[] {ExceptionHashRowService.class},
            (proxy, method, args) -> {
              if ("create".equals(method.getName())) {
                ExceptionHashRow row = (ExceptionHashRow) args[0];
                if (String.valueOf(row.getStackTraceExample()).contains(UNREGISTRABLE_EXCEPTION)) {
                  throw new IllegalStateException("The registration was made to fail");
                }
              }
              return invoke(method, service, args);
            });
  }

  /** Calls the method on the target and rethrows the exception of the target as it is. */
  private static Object invoke(Method method, Object target, Object[] args) throws Throwable {
    try {
      return method.invoke(target, args);
    } catch (InvocationTargetException e) {
      throw e.getCause();
    }
  }

  /**
   * Gives the context its own statement counter, wraps its data source into it and plants the
   * failing registration.
   */
  @Configuration
  static class ObservationConfig {

    /** Registers the statement counter before the beans of the context are created. */
    @Bean
    static BeanFactoryPostProcessor statementCounterRegistrar() {
      return beanFactory -> beanFactory.registerSingleton("sqlStatements", new SqlStatements());
    }

    @Bean
    static BeanPostProcessor observationPostProcessor(SqlStatements statements) {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
          if (bean instanceof DataSource dataSource) {
            return statements.wrap(dataSource);
          }
          if (bean instanceof ExceptionHashRowService service) {
            return withFailingRegistration(service);
          }
          return bean;
        }
      };
    }
  }

  /** Counts the statements which are prepared and run on a data source, by their SQL text. */
  private static final class SqlStatements {
    private final Map<String, StatementCount> statementCounts = new LinkedHashMap<>();

    void reset() {
      statementCounts.clear();
    }

    /**
     * Returns how many times statements which start with the given SQL ran; a batch counts as one.
     */
    long executionCount(String sqlPrefix) {
      long ret = 0;
      for (StatementCount count : countsOf(sqlPrefix)) {
        ret += count.executions;
      }
      return ret;
    }

    /**
     * Returns how many rows were added to the batches of the statements which start with the SQL.
     */
    long addedRowCount(String sqlPrefix) {
      long ret = 0;
      for (StatementCount count : countsOf(sqlPrefix)) {
        ret += count.addedRows;
      }
      return ret;
    }

    private List<StatementCount> countsOf(String sqlPrefix) {
      List<StatementCount> ret = new ArrayList<>();
      for (Map.Entry<String, StatementCount> entry : statementCounts.entrySet()) {
        if (entry.getKey().startsWith(sqlPrefix)) {
          ret.add(entry.getValue());
        }
      }
      return ret;
    }

    /**
     * Returns the data source behind a proxy which counts every statement which runs through it.
     */
    DataSource wrap(DataSource dataSource) {
      return (DataSource)
          Proxy.newProxyInstance(
              DataSource.class.getClassLoader(),
              new Class<?>[] {DataSource.class},
              (proxy, method, args) -> {
                Object ret = invoke(method, dataSource, args);
                return ret instanceof Connection connection ? counted(connection) : ret;
              });
    }

    private Connection counted(Connection connection) {
      return (Connection)
          Proxy.newProxyInstance(
              Connection.class.getClassLoader(),
              new Class<?>[] {Connection.class},
              (proxy, method, args) -> {
                Object ret = invoke(method, connection, args);
                // A callable statement must stay one: the callers of prepareCall cast to it
                if (ret instanceof PreparedStatement statement
                    && !(ret instanceof CallableStatement)) {
                  return counted(statement, (String) args[0]);
                }
                return ret;
              });
    }

    private PreparedStatement counted(PreparedStatement statement, String sql) {
      StatementCount count =
          statementCounts.computeIfAbsent(
              sql.replaceAll("\\s+", " ").trim(), key -> new StatementCount());
      count.preparations++;
      return (PreparedStatement)
          Proxy.newProxyInstance(
              PreparedStatement.class.getClassLoader(),
              new Class<?>[] {PreparedStatement.class},
              (proxy, method, args) -> {
                Object ret = invoke(method, statement, args);
                switch (method.getName()) {
                  case "addBatch" -> count.addedRows++;
                  case "executeQuery",
                          "executeUpdate",
                          "executeLargeUpdate",
                          "execute",
                          "executeBatch" ->
                      count.executions++;
                  default -> {}
                }
                return ret;
              });
    }

    /** Lists the statements which ran, for the message of a failed check. */
    @Override
    public String toString() {
      List<String> ret = new ArrayList<>();
      for (Map.Entry<String, StatementCount> entry : statementCounts.entrySet()) {
        StatementCount count = entry.getValue();
        ret.add(
            "prepared "
                + count.preparations
                + " x, batched rows "
                + count.addedRows
                + ", ran "
                + count.executions
                + " x: "
                + entry.getKey());
      }
      return String.join("\n", ret);
    }

    private static final class StatementCount {
      private long preparations;
      private long addedRows;
      private long executions;
    }
  }
}
