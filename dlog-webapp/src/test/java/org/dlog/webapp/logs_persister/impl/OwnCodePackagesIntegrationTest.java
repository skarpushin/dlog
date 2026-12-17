package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.metrics.LogEventsRateCounter;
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
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.summerb.easycrud.scaffold.EasyCrudScaffold;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * End-to-end check of the own code packages feature on the real schema: the changesets (own code
 * packages table, filtered stack trace example, the removed {@code snooze_alerts} column), the
 * scaffolded {@link OwnCodePackageRowService}, the cache used by the persister and the resulting
 * exception hash and filtered stack trace example.
 *
 * <p>The class is skipped automatically when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class OwnCodePackagesIntegrationTest {

  private static final Duration DEFERRED_CLOSE_MAX_AGE = Duration.ofMillis(200);
  private static final Duration DEFERRED_CLOSE_POLLING = Duration.ofMillis(200);
  private static final String DB_PASSWORD = "dlog-it-password";

  private static final String EXCEPTION_CLASS = "org.summerb.validation.ValidationException";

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
  void ownCodePackagesDriveTheExceptionHashAndTheFilteredStackTrace(
      String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      JdbcTemplate jdbc = jdbcTemplate(ctx);
      OwnCodePackages ownCodePackages = ctx.getBean(OwnCodePackages.class);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      ExceptionHashCalculator calculator = ctx.getBean(ExceptionHashCalculator.class);
      int eventNo = 0;

      // Nothing configured: the whole stack trace is hashed and there is no filtered example
      persister.persist(exceptionEvent(dbCode, ++eventNo, trace(78, false)));
      String fallbackHash = calculator.calculateExceptionHash(trace(78, false));
      assertEquals(1, countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes"), "one exception");
      assertNull(filteredStackTraceExample(jdbc, fallbackHash));

      // Configuring own code packages applies to the next persisted exception right away
      ownCodePackages.replace(List.of("com.acme."));
      assertEquals(
          List.of("com.acme."),
          jdbc.queryForList("SELECT base_package FROM own_code_packages", String.class),
          "the set must be stored");

      // Own code frames only: the library frame, the CGLIB proxy of the own class and the JDK
      // proxy are left out, the throw site keeps its line number
      ExceptionDescription[] firstRun = trace(78, false);
      persister.persist(exceptionEvent(dbCode, ++eventNo, firstRun));
      String ownCodeHash = calculator.calculate(firstRun, List.of("com.acme.")).exceptionHash();
      assertEquals(
          EXCEPTION_CLASS
              + ": \n"
              + "    com.acme.ValidationContextEx.throwIfHasErrors(ValidationContextEx.java:26)\n"
              + "    com.acme.PatientServiceV2Impl.disablePatient(PatientServiceV2Impl.java:1019)\n",
          filteredStackTraceExample(jdbc, ownCodeHash));
      assertEquals(
          1,
          instanceCount(jdbc, ownCodeHash),
          "own code frames must not be registered under the fallback hash");

      // Another app run: the library frame moved to another line and an extra library frame
      // appeared - still the same exception
      persister.persist(exceptionEvent(dbCode, ++eventNo, trace(67, true)));
      assertEquals(2, instanceCount(jdbc, ownCodeHash), "same exception, two occurrences");
      assertEquals(
          2,
          countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes"),
          "still only the fallback one and the own code one");

      // Another throw site in the same own method is another exception
      ExceptionDescription[] otherThrowSite = trace(78, false);
      otherThrowSite[0].getStackTrace()[0].setLineNumber(31);
      persister.persist(exceptionEvent(dbCode, ++eventNo, otherThrowSite));
      assertEquals(3, countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes"));
      assertEquals(2, instanceCount(jdbc, ownCodeHash), "another throw site is another exception");

      // Own code frames are always hashed with their line numbers. The same version redeployed
      // cannot change them, but in a new version of the application an edit above an own code
      // frame below the throw site shifts its line: another exception (accepted trade-off)
      ExceptionDescription[] nextVersion = trace(78, false);
      nextVersion[0].getStackTrace()[2].setLineNumber(1020);
      persister.persist(exceptionEvent(dbCode, ++eventNo, nextVersion));
      assertEquals(4, countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes"));
      assertEquals(2, instanceCount(jdbc, ownCodeHash), "the original exception is unchanged");

      // Another node loads the configured set from DB, without anyone telling it
      OwnCodePackages otherNode =
          new OwnCodePackages(
              ctx.getBean(OwnCodePackageRowService.class),
              System::currentTimeMillis,
              OwnCodePackages.REFRESH_INTERVAL);
      assertEquals(List.of("com.acme."), otherNode.get());

      // Clearing the set brings the fallback way back
      ownCodePackages.replace(List.of());
      assertEquals(List.of(), ownCodePackages.get());
      persister.persist(exceptionEvent(dbCode, ++eventNo, trace(78, false)));
      assertEquals(
          2, instanceCount(jdbc, fallbackHash), "registered under the fallback hash again");
      assertEquals(4, countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes"));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void changesetsAreAppliedOnTheRealDatabase(String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = buildContext(profile)) {
      JdbcTemplate jdbc = jdbcTemplate(ctx);

      assertEquals(
          0,
          columnCount(jdbc, "exception_hashes", "snooze_alerts"),
          "the unused flag must be gone");
      assertEquals(1, columnCount(jdbc, "exception_hashes", "filtered_stack_trace_example"));
      assertEquals(1, columnCount(jdbc, "own_code_packages", "base_package"));
    }
  }

  /**
   * A validation failure thrown in own code through a dependency: {@code libraryFrameLine} is the
   * line of the dependency's frame, i.e. what differs between two app runs.
   */
  private static ExceptionDescription[] trace(int libraryFrameLine, boolean extraLibraryFrame) {
    List<StackTraceRow> frames = new ArrayList<>();
    frames.add(
        frame("com.acme.ValidationContextEx", "throwIfHasErrors", "ValidationContextEx.java", 26));
    frames.add(
        frame("org.summerb.easycrud.Validator", "validate", "Validator.java", libraryFrameLine));
    if (extraLibraryFrame) {
      frames.add(frame("org.springframework.aop.Proxy", "invoke", "Proxy.java", 10));
    }
    frames.add(
        frame(
            "com.acme.PatientServiceV2Impl", "disablePatient", "PatientServiceV2Impl.java", 1019));
    frames.add(
        frame(
            "com.acme.PatientServiceV2Impl$$SpringCGLIB$$0", "disablePatient", "<generated>", -1));
    frames.add(frame("jdk.proxy3.$Proxy305", "update", null, 0));
    frames.add(frame("java.lang.Thread", "run", "Thread.java", 840));

    ExceptionDescription ret = new ExceptionDescription();
    ret.setExceptionClass(EXCEPTION_CLASS);
    ret.setStackTrace(frames.toArray(new StackTraceRow[0]));
    return new ExceptionDescription[] {ret};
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

  private static LogEventData exceptionEvent(
      String dbCode, int eventNo, ExceptionDescription[] exceptionsChain) {
    LogEventData ret = new LogEventData();
    ret.setTraceId("ot" + dbCode + eventNo);
    ret.setSpanId("os" + dbCode + eventNo);
    ret.setTimeStamp(System.currentTimeMillis());
    ret.setMessage("boom " + eventNo);
    ret.setSeverity("ERROR");
    ret.setThread("it-thread");
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");
    ret.setExceptionsChain(exceptionsChain);
    return ret;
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
    ctx.register(OwnCodePackagesItConfig.class);
    ctx.refresh();
    return ctx;
  }

  /** Same wiring as the production {@code ServicesConfig}, reduced to what the persister needs. */
  @Configuration
  @Import({EasyCrudConfigPostgres.class, EasyCrudConfigMariaDB.class})
  static class OwnCodePackagesItConfig {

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
    ExceptionHashRowService exceptionHashRowService(EasyCrudScaffold scaffold) {
      return scaffold.fromService(
          ExceptionHashRowService.class, ExceptionHashRowService.TERM, "exception_hashes");
    }

    @Bean
    OwnCodePackageRowService ownCodePackageRowService(EasyCrudScaffold scaffold) {
      return scaffold.fromService(
          OwnCodePackageRowService.class, OwnCodePackageRowService.TERM, "own_code_packages");
    }

    @Bean
    OwnCodePackages ownCodePackages(OwnCodePackageRowService ownCodePackageRowService) {
      return new OwnCodePackages(
          ownCodePackageRowService, System::currentTimeMillis, OwnCodePackages.REFRESH_INTERVAL);
    }

    @Bean
    ExceptionHashCalculator exceptionHashCalculator() {
      return new ExceptionHashCalculatorImpl();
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

  private static JdbcTemplate jdbcTemplate(AnnotationConfigApplicationContext ctx) {
    return new JdbcTemplate(ctx.getBean(DataSource.class));
  }

  private static long countRows(JdbcTemplate jdbc, String sql, Object... args) {
    Long ret = jdbc.queryForObject(sql, Long.class, args);
    return ret == null ? -1L : ret;
  }

  private static long instanceCount(JdbcTemplate jdbc, String exceptionHash) {
    return countRows(
        jdbc,
        "SELECT COUNT(*) FROM exception_instances WHERE exception_id = "
            + "(SELECT id FROM exception_hashes WHERE exception_hash = ?)",
        exceptionHash);
  }

  private static String filteredStackTraceExample(JdbcTemplate jdbc, String exceptionHash) {
    return jdbc.queryForObject(
        "SELECT filtered_stack_trace_example FROM exception_hashes WHERE exception_hash = ?",
        String.class,
        exceptionHash);
  }

  private static int columnCount(JdbcTemplate jdbc, String tableName, String columnName) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM information_schema.columns WHERE table_name = ? AND column_name = ?",
        Integer.class,
        tableName,
        columnName);
  }
}
