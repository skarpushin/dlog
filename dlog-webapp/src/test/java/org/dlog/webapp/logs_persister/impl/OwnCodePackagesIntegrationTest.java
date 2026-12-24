package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.LogsIndexTestContext;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.summerb.validation.ValidationException;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * End-to-end check of the own code packages feature on the real schema: the changesets (own code
 * packages table, filtered stack trace example, the removed {@code snooze_alerts} column), the
 * scaffolded {@link org.dlog.webapp.db.dao.OwnCodePackageRowService}, the cache used by the
 * persister and the resulting exception hash and filtered stack trace example.
 *
 * <p>The class is skipped automatically when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class OwnCodePackagesIntegrationTest {

  private static final LogsIndexTestContext logsIndex = new LogsIndexTestContext();

  private static final String EXCEPTION_CLASS = "org.summerb.validation.ValidationException";

  @BeforeAll
  static void startDatabases() {
    logsIndex.start();
  }

  @AfterAll
  static void stopDatabases() {
    logsIndex.close();
  }

  /** The third argument keeps the ids of the two databases apart in the stored traces. */
  static Stream<Arguments> databases() {
    return Stream.of(
        Arguments.of("postgres", "db-postgresql", "P"), Arguments.of("mariadb", "db-mariadb", "M"));
  }

  @TempDir Path lineFilesDir;

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void ownCodePackagesDriveTheExceptionHashAndTheFilteredStackTrace(
      String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      JdbcTemplate jdbc = LogsIndexTestContext.jdbcTemplate(ctx);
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
          jdbc.queryForList(
              """
                  SELECT base_package
                  FROM own_code_packages
                  """,
              String.class),
          "the set must be stored");

      // Own code frames only: the library frame, the CGLIB proxy of the own class and the JDK
      // proxy are left out, the throw site keeps its line number
      ExceptionDescription[] firstRun = trace(78, false);
      persister.persist(exceptionEvent(dbCode, ++eventNo, firstRun));
      String ownCodeHash = calculator.calculate(firstRun, List.of("com.acme.")).getExceptionHash();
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
          new OwnCodePackagesImpl(
              ctx.getBean(OwnCodePackageRowService.class),
              System::currentTimeMillis,
              OwnCodePackages.REFRESH_INTERVAL);
      assertEquals(List.of("com.acme."), otherNode.getBasePackages());

      // An entry that is not a package is rejected by the validation of the row. The replacement
      // is one transaction, so the row deleted before the rejected one was created is back
      assertThrows(ValidationException.class, () -> ownCodePackages.replace(List.of("com..x.")));
      assertEquals(
          List.of("com.acme."),
          jdbc.queryForList("SELECT base_package FROM own_code_packages", String.class),
          "a rejected replacement must leave the stored set as it was");
      assertEquals(List.of("com.acme."), ownCodePackages.getBasePackages());

      // Clearing the set brings the fallback way back
      ownCodePackages.replace(List.of());
      assertEquals(List.of(), ownCodePackages.getBasePackages());
      persister.persist(exceptionEvent(dbCode, ++eventNo, trace(78, false)));
      assertEquals(
          2, instanceCount(jdbc, fallbackHash), "registered under the fallback hash again");
      assertEquals(4, countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes"));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void changesetsAreAppliedOnTheRealDatabase(String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      JdbcTemplate jdbc = LogsIndexTestContext.jdbcTemplate(ctx);

      assertEquals(
          0,
          columnCount(jdbc, "exception_hashes", "snooze_alerts"),
          "the unused flag must be gone");
      assertEquals(1, columnCount(jdbc, "exception_hashes", "filtered_stack_trace_example"));
      assertEquals(1, columnCount(jdbc, "own_code_packages", "base_package"));
    }
  }

  /**
   * Builds a validation failure that is thrown in own code through a dependency; {@code
   * libraryFrameLine} is the line of the dependency's frame, that is, what differs between two app
   * runs.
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

  /** Builds the application context of the given database on an empty logs index. */
  private AnnotationConfigApplicationContext emptyIndex(String profile) {
    AnnotationConfigApplicationContext ctx =
        logsIndex.buildContext(profile, lineFilesDir.toString());
    LogsIndexTestContext.deleteStoredRows(ctx);
    return ctx;
  }
}
