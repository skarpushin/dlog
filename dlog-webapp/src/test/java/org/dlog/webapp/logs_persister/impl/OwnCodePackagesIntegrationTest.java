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
 * persister, the filtered stack trace example the set leads to, and the exception hash, which does
 * not depend on the set.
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
  void ownCodePackagesDriveOnlyTheFilteredStackTraceExample(
      String db, String profile, String dbCode) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      JdbcTemplate jdbc = LogsIndexTestContext.jdbcTemplate(ctx);
      OwnCodePackages ownCodePackages = ctx.getBean(OwnCodePackages.class);
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      ExceptionHashCalculator calculator = ctx.getBean(ExceptionHashCalculator.class);
      int eventNo = 0;

      // Nothing configured: the whole stack trace is hashed and there is no filtered example
      persister.persist(exceptionEvent(dbCode, ++eventNo, trace(78, false)));
      String wholeTraceHash = calculator.calculateExceptionHash(trace(78, false));
      assertEquals(1, countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes"), "one exception");
      assertNull(filteredStackTraceExample(jdbc, wholeTraceHash));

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

      // The hash does not depend on the set: the same exception is registered under the same hash.
      // The row registered before the set was configured stays without a filtered example
      persister.persist(exceptionEvent(dbCode, ++eventNo, trace(78, false)));
      assertEquals(2, instanceCount(jdbc, wholeTraceHash), "same exception, two occurrences");
      assertNull(filteredStackTraceExample(jdbc, wholeTraceHash));
      assertEquals(1, countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes"));

      // A newly registered exception gets the filtered example: only the frames of the own code,
      // without the library frame, the CGLIB proxy of the own class and the JDK proxy
      ExceptionDescription[] otherRootCause = trace(67, true);
      persister.persist(exceptionEvent(dbCode, ++eventNo, otherRootCause));
      String otherRootCauseHash = calculator.calculateExceptionHash(otherRootCause);
      assertEquals(
          EXCEPTION_CLASS
              + ": \n"
              + "    com.acme.ValidationContextEx.throwIfHasErrors(ValidationContextEx.java:26)\n"
              + "    com.acme.PatientServiceV2Impl.disablePatient(PatientServiceV2Impl.java:1019)\n",
          filteredStackTraceExample(jdbc, otherRootCauseHash));

      // The own code frames are the same, but the library frames differ: another line of the
      // library's frame and an extra library frame mean another root cause, hence another exception
      assertEquals(2, countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes"));
      assertEquals(
          2, instanceCount(jdbc, wholeTraceHash), "the other root cause gets a row of its own");

      // Another throw site in the same own method is another exception
      ExceptionDescription[] otherThrowSite = trace(78, false);
      otherThrowSite[0].getStackTrace()[0].setLineNumber(31);
      persister.persist(exceptionEvent(dbCode, ++eventNo, otherThrowSite));
      assertEquals(3, countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes"));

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

      // Clearing the set leaves the hash as it was, and a newly registered exception is stored
      // without a filtered example
      ownCodePackages.replace(List.of());
      assertEquals(List.of(), ownCodePackages.getBasePackages());
      persister.persist(exceptionEvent(dbCode, ++eventNo, trace(78, false)));
      assertEquals(3, instanceCount(jdbc, wholeTraceHash), "registered under the same hash again");
      ExceptionDescription[] anotherLine = trace(79, false);
      persister.persist(exceptionEvent(dbCode, ++eventNo, anotherLine));
      assertEquals(4, countRows(jdbc, "SELECT COUNT(*) FROM exception_hashes"));
      assertNull(filteredStackTraceExample(jdbc, calculator.calculateExceptionHash(anotherLine)));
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
   * Builds a validation failure that is thrown in own code through a dependency. {@code
   * libraryFrameLine} is the line of the dependency's frame right below the throw site, and {@code
   * extraLibraryFrame} adds one more frame of a dependency.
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
