package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.config.EasyCrudConfigMariaDB;
import org.dlog.webapp.config.EasyCrudConfigPostgres;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.db.dao.SpanRowDao;
import org.dlog.webapp.db.dao.SpanRowDaoImpl;
import org.dlog.webapp.db.dao.SpanRowParameterSourceBuilder;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.metrics.LogEventsRateCounter;
import org.dlog.webapp.metrics.impl.LogEventsRateCounterImpl;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.summerb.easycrud.scaffold.EasyCrudScaffold;
import org.summerb.utils.exceptions.ExceptionUtils;
import org.summerb.validation.ValidationException;
import org.summerb.validation.errors.DuplicateRecord;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Integration test for graceful handling of duplicate exception-hash registration in {@link
 * LogsPersistServiceImpl#persist}.
 *
 * <p>Persistence is sharded by trace id, so the same exception (same hash) occurring in traces of
 * different shards hits the check-then-act sequence (cache miss -> SELECT -> INSERT) concurrently
 * on different threads. When two such INSERTs race, the loser violates the {@code
 * ux_exception_hash} unique index. Previously that failure aborted the whole event (no exception
 * instance, no span update, no log line); now {@code storeExceptionInfoIfAny} gracefully adopts the
 * already-created row instead.
 *
 * <p>Runs against real PostgreSQL and MariaDB containers using the production dialect
 * configurations and Liquibase schema, so the actual duplicate-key translation of each driver is
 * exercised. The concurrent-registration race is simulated deterministically by a proxy which, on
 * the first {@code create}, plants a competing row with the same hash right before delegating.
 *
 * <p>The class is skipped automatically when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class LogsPersistServiceImplDuplicateExceptionIntegrationTest {

  private static final Duration DEFERRED_CLOSE_MAX_AGE = Duration.ofMillis(200);
  private static final Duration DEFERRED_CLOSE_POLLING = Duration.ofMillis(200);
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

  /**
   * Documents what actually happens when the same exception hash is created twice, per dialect:
   *
   * <p>On PostgreSQL, SummerB's translator parses the driver error and surfaces the violated
   * constraint as a {@link ValidationException} carrying a {@link DuplicateRecord} error.
   *
   * <p>On MariaDB, the translator only recognizes indexes following SummerB's {@code *_UNIQUE}
   * naming convention; because the index here is {@code ux_exception_hash}, it does not translate
   * the violation and the Spring {@link DuplicateKeyException} stays in the cause chain.
   *
   * <p>The graceful handling in {@code storeExceptionInfoIfAny} detects duplicates through either
   * signal (see {@code isDuplicateRecordError}).
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void creatingDuplicateExceptionHashThrowsDuplicateIndicatingError(
      String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      ExceptionHashRowService service = ctx.getBean(ExceptionHashRowService.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);

      String hash = "dup-direct-" + dbCode + "-" + System.nanoTime();
      service.create(hashRow(hash, "first"));

      RuntimeException ex =
          assertThrows(RuntimeException.class, () -> service.create(hashRow(hash, "second")));

      if ("db-postgresql".equals(profile)) {
        ValidationException validationException =
            ExceptionUtils.findExceptionOfType(ex, ValidationException.class);
        assertNotNull(validationException, "expected ValidationException but got: " + ex);
        assertTrue(
            validationException.hasErrorOfType(DuplicateRecord.class),
            "expected DuplicateRecord validation error but got: " + validationException);
      } else {
        assertNotNull(
            ExceptionUtils.findExceptionOfType(ex, DuplicateKeyException.class),
            "expected DuplicateKeyException in the cause chain but got: " + ex);
      }

      assertEquals(
          1,
          countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes WHERE exception_hash = ?", hash),
          "exactly one row must exist for the hash");
    }
  }

  /**
   * Regression test for the lost-insert race: while our SELECT-to-INSERT window is open, another
   * shard/node registers the same hash. The event must persist completely (hash row kept from the
   * winner, exception instance referencing the winner's id, span marked, log line readable) instead
   * of being dropped with a constraint violation.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void persistSurvivesLostInsertRaceOnFirstRegistration(String db, String profile, String dbCode)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      DuplicateRegistrationRace race = ctx.getBean(DuplicateRegistrationRace.class);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);

      String exceptionClass = "dlogit.lost.Race_" + dbCode;
      String hash = expectedHash(exceptionClass);
      String traceId = "r" + dbCode + "1";
      String spanId = "s" + dbCode + "1";
      String message = "boom " + exceptionClass;
      LogEventData event = exceptionEvent(traceId, spanId, exceptionClass, message);

      race.armed.set(true);
      try {
        assertDoesNotThrow(() -> persister.persist(event));
      } finally {
        race.armed.set(false);
      }

      assertEquals(
          1, race.plantedCount.get(), "exactly one concurrent winner must have been planted");
      assertEquals(
          1,
          countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes WHERE exception_hash = ?", hash),
          "exactly one hash row must exist despite the concurrent registration");
      String stackExample =
          queryString(
              jdbc,
              "SELECT stack_trace_example FROM exception_hashes WHERE exception_hash = ?",
              hash);
      assertTrue(
          stackExample.startsWith("WINNER"),
          "winner's row must survive, got stackTraceExample: " + stackExample);
      Long winnerId =
          queryLong(jdbc, "SELECT id FROM exception_hashes WHERE exception_hash = ?", hash);
      Long instanceExceptionId =
          queryLong(
              jdbc, "SELECT exception_id FROM exception_instances WHERE trace_id = ?", traceId);
      assertEquals(
          winnerId,
          instanceExceptionId,
          "event's exception instance must reference the winner's row id");
      assertTrue(
          jdbcTemplate(ctx)
              .queryForObject(
                  "SELECT has_exception FROM spans WHERE id = ?", Boolean.class, spanId),
          "span must be marked as having exception");
      assertEquals(
          event.getTimeStamp(),
          queryLong(jdbc, "SELECT bucket FROM spans WHERE id = ?", spanId),
          "the first span establishes its trace bucket");

      assertEquals(
          List.of(message),
          pollLines(ctx.getBean(LogLinesIoService.class), traceId, event.getTimeStamp(), 1));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void spansInheritTheFirstTraceBucketRegardlessOfArrivalOrder(
      String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      long startedAt = 1_725_000_000_000L;

      String parentFirstTrace = "pft" + dbCode;
      String parentId = "pr" + dbCode;
      String parentChildId = "pc" + dbCode;
      persister.persist(bucketEvent(parentFirstTrace, parentId, null, startedAt));
      persister.persist(bucketEvent(parentFirstTrace, parentChildId, parentId, startedAt + 1_000));
      assertEquals(
          startedAt,
          queryLong(jdbc, "SELECT bucket FROM spans WHERE id = ?", parentChildId),
          "a child must use its parent's bucket");

      String traceFallbackTrace = "tft" + dbCode;
      String existingSpanId = "ex" + dbCode;
      String fallbackChildId = "fc" + dbCode;
      persister.persist(bucketEvent(traceFallbackTrace, existingSpanId, null, startedAt + 2_000));
      persister.persist(
          bucketEvent(traceFallbackTrace, fallbackChildId, "mp" + dbCode, startedAt + 3_000));
      assertEquals(
          startedAt + 2_000,
          queryLong(jdbc, "SELECT bucket FROM spans WHERE id = ?", fallbackChildId),
          "when the parent is missing, a child must use an existing trace bucket");

      String emptyTrace = "et" + dbCode;
      String emptyTraceSpan = "es" + dbCode;
      persister.persist(bucketEvent(emptyTrace, emptyTraceSpan, null, startedAt + 4_000));
      assertEquals(
          startedAt + 4_000,
          queryLong(jdbc, "SELECT bucket FROM spans WHERE id = ?", emptyTraceSpan),
          "the first span must establish its trace bucket from startedAt");

      String childFirstTrace = "cft" + dbCode;
      String lateRootId = "lr" + dbCode;
      String earlyChildId = "ec" + dbCode;
      persister.persist(bucketEvent(childFirstTrace, earlyChildId, lateRootId, startedAt + 5_000));
      persister.persist(bucketEvent(childFirstTrace, lateRootId, null, startedAt + 6_000));
      assertEquals(
          startedAt + 5_000,
          queryLong(jdbc, "SELECT bucket FROM spans WHERE id = ?", lateRootId),
          "a root arriving after a child must adopt the child's bucket");

      SpanRow parentRow = ctx.getBean(SpanRowService.class).findById(parentId);
      parentRow.setBucket(startedAt + 99_000);
      ctx.getBean(SpanRowDao.class).update(parentRow);
      assertEquals(
          startedAt,
          queryLong(jdbc, "SELECT bucket FROM spans WHERE id = ?", parentId),
          "the deferred span update must not modify the established bucket");
    }
  }

  /**
   * An exception registered long ago (present in DB but absent from the short-lived cache) must be
   * reused: the second event references the same hash row and both log lines persist, no matter how
   * many times the same exception is registered.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void persistReusesAlreadyRegisteredExceptionHashFromColdCache(
      String db, String profile, String dbCode) throws Exception {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      String exceptionClass = "dlogit.cold.Cold_" + dbCode;
      String hash = expectedHash(exceptionClass);

      String traceA = "c" + dbCode + "1";
      String spanA = "t" + dbCode + "1";
      String traceB = "c" + dbCode + "2";
      String spanB = "t" + dbCode + "2";
      LogEventData eventA = exceptionEvent(traceA, spanA, exceptionClass, "first occurrence");
      persister.persist(eventA);

      // Fresh instance => cold exceptionHashRowCache; DB row must be found and reused
      LogsPersistServiceImpl coldCache =
          new LogsPersistServiceImpl(
              ctx.getBean(SpanRowService.class),
              ctx.getBean(LogLinesIoService.class),
              ctx.getBean(SpanRowDao.class),
              ctx.getBean(ExceptionHashRowService.class),
              ctx.getBean(ExceptionInstanceRowService.class),
              ctx.getBean(LogEventsRateCounter.class),
              ctx.getBean(ExceptionHashCalculator.class),
              ctx.getBean(OwnCodePackages.class),
              2);
      LogEventData eventB = exceptionEvent(traceB, spanB, exceptionClass, "second occurrence");
      coldCache.persist(eventB);

      assertEquals(
          1,
          countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes WHERE exception_hash = ?", hash),
          "already-registered exception must not be created twice");
      assertEquals(
          2,
          countRows(
              jdbc,
              "SELECT COUNT(*) FROM exception_instances WHERE trace_id IN (?, ?)",
              traceA,
              traceB),
          "each event must produce its own exception instance");
      assertEquals(
          1,
          countRows(
              jdbc,
              "SELECT COUNT(DISTINCT exception_id) FROM exception_instances WHERE trace_id IN (?, ?)",
              traceA,
              traceB),
          "both instances must reference the same hash row");

      LogLinesIoService io = ctx.getBean(LogLinesIoService.class);
      assertEquals(List.of("first occurrence"), pollLines(io, traceA, eventA.getTimeStamp(), 1));
      assertEquals(List.of("second occurrence"), pollLines(io, traceB, eventB.getTimeStamp(), 1));
    }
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
    ctx.register(DuplicateExceptionItConfig.class);
    ctx.refresh();
    return ctx;
  }

  /**
   * Provides a minimal production-faithful data-layer context, with the real dialect configuration
   * (including its DAO exception translator, which surfaces the duplicate-key error), the Liquibase
   * schema and the same scaffolded services as {@code DataAccessConfig}.
   */
  @Configuration
  @Import({EasyCrudConfigPostgres.class, EasyCrudConfigMariaDB.class})
  static class DuplicateExceptionItConfig {

    @Bean
    DataSource dataSource(
        @Value("${db.url}") String url,
        @Value("${db.username}") String username,
        @Value("${db.password}") String password) {
      return new DriverManagerDataSource(url, username, password);
    }

    @Bean
    SpringLiquibase springLiquibase(
        DataSource dataSource, @Value("${logdata.storage.base-path}") String basePath) {
      SpringLiquibase ret = new SpringLiquibase();
      ret.setDataSource(dataSource);
      ret.setChangeLog("classpath:/db/changelog/db.changelog-master.yaml");
      ret.setChangeLogParameters(Map.of("logdataBasePath", basePath));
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
    ExceptionHashRowService exceptionHashRowService(
        EasyCrudScaffold scaffold, DuplicateRegistrationRace race) {
      return race.wrap(
          scaffold.fromService(
              ExceptionHashRowService.class, ExceptionHashRowService.TERM, "exception_hashes"));
    }

    @Bean
    DuplicateRegistrationRace duplicateRegistrationRace() {
      return new DuplicateRegistrationRace();
    }

    @Bean
    LogEventsRateCounter logEventsRateCounter() {
      return new LogEventsRateCounterImpl(System::currentTimeMillis);
    }

    @Bean
    LogLinesIoService logLinesIoService(@Value("${logdata.storage.base-path}") String basePath) {
      return new LogLinesIoServiceFileBasedImpl(
          basePath, 2, DEFERRED_CLOSE_MAX_AGE, DEFERRED_CLOSE_POLLING);
    }

    @Bean
    ExceptionHashCalculator exceptionHashCalculator() {
      return new ExceptionHashCalculatorImpl();
    }

    @Bean
    OwnCodePackageRowService ownCodePackageRowService(EasyCrudScaffold scaffold) {
      return scaffold.fromService(
          OwnCodePackageRowService.class, OwnCodePackageRowService.TERM, "own_code_packages");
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
        LogEventsRateCounter logEventsRateCounter,
        ExceptionHashCalculator exceptionHashCalculator,
        OwnCodePackages ownCodePackages) {
      return new LogsPersistServiceImpl(
          spanRowService,
          logLinesIoService,
          spanRowDao,
          exceptionHashRowService,
          exceptionInstanceRowService,
          logEventsRateCounter,
          exceptionHashCalculator,
          ownCodePackages,
          2);
    }
  }

  /**
   * Wraps the real {@link ExceptionHashRowService} so that, while armed, every {@code create} call
   * first inserts a competing row with the same hash via the real service - deterministically
   * simulating a concurrent registration by another shard or node between the caller's SELECT and
   * INSERT (the caller's SELECT has already returned null, so it proceeds to INSERT and hits the
   * unique constraint).
   */
  static final class DuplicateRegistrationRace {
    final AtomicBoolean armed = new AtomicBoolean(false);
    final AtomicInteger plantedCount = new AtomicInteger();

    ExceptionHashRowService wrap(ExceptionHashRowService real) {
      return (ExceptionHashRowService)
          Proxy.newProxyInstance(
              ExceptionHashRowService.class.getClassLoader(),
              new Class<?>[] {ExceptionHashRowService.class},
              (proxy, method, args) -> {
                if (armed.get() && "create".equals(method.getName())) {
                  ExceptionHashRow loserRow = (ExceptionHashRow) args[0];
                  ExceptionHashRow winner = new ExceptionHashRow();
                  winner.setExceptionHash(loserRow.getExceptionHash());
                  winner.setStackTraceExample(
                      "WINNER stack trace example for " + loserRow.getExceptionHash());
                  winner.setMessageChainExample("WINNER message chain example");
                  winner.setLastSeenAt(loserRow.getLastSeenAt());
                  real.create(winner);
                  plantedCount.incrementAndGet();
                }
                try {
                  return method.invoke(real, args);
                } catch (InvocationTargetException e) {
                  throw e.getCause();
                }
              });
    }
  }

  private static JdbcTemplate jdbcTemplate(ApplicationContext ctx) {
    return new JdbcTemplate(ctx.getBean(DataSource.class));
  }

  private static long countRows(JdbcTemplate jdbc, String sql, Object... args) {
    Long ret = jdbc.queryForObject(sql, Long.class, args);
    return ret == null ? -1L : ret;
  }

  private static String queryString(JdbcTemplate jdbc, String sql, Object... args) {
    return jdbc.queryForObject(sql, String.class, args);
  }

  private static Long queryLong(JdbcTemplate jdbc, String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private static List<String> pollLines(
      LogLinesIoService io, String traceId, long bucketMillis, int expectedCount)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + 2_000;
    List<String> collected = new ArrayList<>();
    while (System.currentTimeMillis() < deadline) {
      collected.clear();
      io.pump(
          traceId,
          bucketMillis,
          dto -> {
            collected.add(dto.getMessage());
            return true;
          });
      if (collected.size() >= expectedCount) {
        return collected;
      }
      Thread.sleep(25);
    }
    throw new AssertionError(
        "expected "
            + expectedCount
            + " lines for trace "
            + traceId
            + " within deadline, got "
            + collected);
  }

  private static LogEventData exceptionEvent(
      String traceId, String spanId, String exceptionClass, String message) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(traceId);
    ret.setSpanId(spanId);
    ret.setTimeStamp(System.currentTimeMillis());
    ret.setMessage(message);
    ret.setSeverity("ERROR");
    ret.setThread("it-thread");
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");

    ExceptionDescription ex = new ExceptionDescription();
    ex.setExceptionClass(exceptionClass);
    ex.setMessage(message);
    ex.setStackTrace(stackFrames());
    ret.setExceptionsChain(new ExceptionDescription[] {ex});
    return ret;
  }

  private static LogEventData bucketEvent(
      String traceId, String spanId, String parentSpanId, long timestamp) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(traceId);
    ret.setSpanId(spanId);
    ret.setParentSpanId(parentSpanId);
    ret.setTimeStamp(timestamp);
    ret.setMessage("bucket test event");
    ret.setSeverity("INFO");
    ret.setThread("it-thread");
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");
    return ret;
  }

  /** Provides the fixed frame set that the test exceptions use. */
  private static StackTraceRow[] stackFrames() {
    StackTraceRow frame1 = new StackTraceRow();
    frame1.setClassName("dlogit.Boom");
    frame1.setMethodName("explode");
    frame1.setFileName("Boom.java");
    frame1.setLineNumber(42);
    StackTraceRow frame2 = new StackTraceRow();
    frame2.setClassName("dlogit.Runner");
    frame2.setMethodName("run");
    frame2.setFileName("Runner.java");
    frame2.setLineNumber(7);
    return new StackTraceRow[] {frame1, frame2};
  }

  /**
   * Hash as the production calculator computes it for an exception with the fixed frame set; the
   * hash definition itself is pinned by {@code ExceptionHashCalculatorImplTest}.
   */
  private static String expectedHash(String exceptionClass) {
    ExceptionDescription ex = new ExceptionDescription();
    ex.setExceptionClass(exceptionClass);
    ex.setStackTrace(stackFrames());
    return new ExceptionHashCalculatorImpl()
        .calculateExceptionHash(new ExceptionDescription[] {ex});
  }

  private static ExceptionHashRow hashRow(String hash, String exampleSuffix) {
    ExceptionHashRow ret = new ExceptionHashRow();
    ret.setExceptionHash(hash);
    ret.setStackTraceExample("stack trace example " + exampleSuffix);
    ret.setMessageChainExample("message chain example " + exampleSuffix);
    ret.setLastSeenAt(System.currentTimeMillis());
    return ret;
  }
}
