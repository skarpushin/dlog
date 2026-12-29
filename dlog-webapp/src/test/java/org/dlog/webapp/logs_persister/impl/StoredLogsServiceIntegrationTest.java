package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.LogsIndexTestContext;
import org.dlog.webapp.db.dao.FileShardBlockRowService;
import org.dlog.webapp.db.rows.FileShardBlockRow;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.StoredLogsService;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Checks {@link StoredLogsServiceImpl} on the real schema and file storage: which rows and files
 * each deletion removes, and what the stored logs size reports afterwards. The traces are stored
 * through the real persister.
 */
@Testcontainers(disabledWithoutDocker = true)
class StoredLogsServiceIntegrationTest {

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
  void deleteIndexRowsRemovesTheRowsOfTheGivenTracesAndKeepsTheRest(String db, String profile)
      throws IOException {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      JdbcTemplate jdbc = LogsIndexTestContext.jdbcTemplate(ctx);
      StoredLogsService storedLogsService = ctx.getBean(StoredLogsService.class);
      storeTwoTracesSharingOneException(ctx);
      // A block of the directory for each trace, which nobody wrote
      LocalDate today = LocalDate.now(Clock.systemUTC());
      FileShardBlockRowService blockRowService = ctx.getBean(FileShardBlockRowService.class);
      blockRowService.create(blockRow("t1", today, 0));
      blockRowService.create(blockRow("t2", today, 0));
      long filesBefore = countStoredFiles(basePath);

      storedLogsService.deleteIndexRows(List.of("t1"));

      assertEquals(List.of("t2"), traceIds(jdbc, "spans"));
      assertEquals(List.of("t2"), traceIds(jdbc, "exception_instances"));
      assertEquals(
          List.of("t2"), traceIds(jdbc, "file_shard_blocks"), "the blocks of the trace must go");
      assertEquals(1, countRows(jdbc, "exception_hashes"), "the hash is shared by the traces");
      assertEquals(filesBefore, countStoredFiles(basePath), "the log files must stay");
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void deleteAllRemovesEveryRowEveryFileAndStartsTheSizeFromZeroAgain(String db, String profile)
      throws IOException {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      JdbcTemplate jdbc = LogsIndexTestContext.jdbcTemplate(ctx);
      StoredLogsService storedLogsService = ctx.getBean(StoredLogsService.class);
      StoredLogsSizeCache sizeCache = ctx.getBean(StoredLogsSizeCache.class);
      storeTwoTracesSharingOneException(ctx);
      // A file of an earlier run, complete on disk: the size of the open files is not visible yet
      Files.write(basePath.resolve("stored-earlier.log"), new byte[1_024]);
      long sizeBefore = sizeCache.get().getSizeBytes();
      assertTrue(sizeBefore > 0, "the stored files must be counted");
      // A block of the directory, which nobody wrote
      LocalDate today = LocalDate.now(Clock.systemUTC());
      ctx.getBean(FileShardBlockRowService.class).create(blockRow("t1", today, 0));

      storedLogsService.deleteAll();

      assertEquals(0, countRows(jdbc, "spans"));
      assertEquals(0, countRows(jdbc, "exception_instances"));
      assertEquals(0, countRows(jdbc, "exception_hashes"));
      assertEquals(0, countRows(jdbc, "file_shard_blocks"), "the block directory must be emptied");
      assertEquals(0, countStoredFiles(basePath), "every log file must be gone");
      assertEquals(0, sizeCache.get().getSizeBytes(), "the size must start from zero again");
    }
  }

  /** Returns a directory row which says that the trace has a block of the given file shard. */
  private static FileShardBlockRow blockRow(String traceId, LocalDate date, int fileShardIndex) {
    FileShardBlockRow ret = new FileShardBlockRow();
    ret.setTraceId(traceId);
    ret.setFileShardDate(date);
    ret.setFileShardIndex(fileShardIndex);
    ret.setBlockOffset(0);
    ret.setCompressedSize(100);
    return ret;
  }

  /** Stores two traces, each with a span and an exception occurrence of the same exception. */
  private static void storeTwoTracesSharingOneException(AnnotationConfigApplicationContext ctx) {
    LogsPersistService persister = ctx.getBean(LogsPersistService.class);
    for (int traceNo = 1; traceNo <= 2; traceNo++) {
      String traceId = "t" + traceNo;
      persister.persist(event(traceId, "p" + traceNo));
      LogEventData exceptionEvent = event(traceId, "f" + traceNo);
      exceptionEvent.setExceptionsChain(exception());
      persister.persist(exceptionEvent);
    }
  }

  private static LogEventData event(String traceId, String spanId) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(traceId);
    ret.setSpanId(spanId);
    ret.setTimeStamp(System.currentTimeMillis());
    ret.setMessage("event of span " + spanId);
    ret.setSeverity("INFO");
    ret.setThread("it-thread");
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");
    return ret;
  }

  private static ExceptionDescription[] exception() {
    StackTraceRow frame = new StackTraceRow();
    frame.setClassName("com.acme.AcmeService");
    frame.setMethodName("doWork");
    frame.setFileName("AcmeService.java");
    frame.setLineNumber(42);

    ExceptionDescription ret = new ExceptionDescription();
    ret.setExceptionClass("java.lang.IllegalStateException");
    ret.setMessage("boom");
    ret.setStackTrace(new StackTraceRow[] {frame});
    return new ExceptionDescription[] {ret};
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

  private static long countStoredFiles(Path directory) throws IOException {
    try (Stream<Path> files = Files.walk(directory)) {
      return files.filter(Files::isRegularFile).count();
    }
  }

  /** Builds the application context of the given database on an empty logs index. */
  private AnnotationConfigApplicationContext emptyIndex(String profile) {
    AnnotationConfigApplicationContext ctx = logsIndex.buildContext(profile, basePath.toString());
    LogsIndexTestContext.deleteStoredRows(ctx);
    return ctx;
  }
}
