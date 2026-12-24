package org.dlog.webapp.tasks.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.apache.commons.io.FileUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.dlog.webapp.LogsIndexTestContext;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.StoredLogsService;
import org.dlog.webapp.logs_persister.impl.LogLinesIoServiceFileBasedImpl;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.dlog.webapp.utils.StorageSize;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Runs the clean-up task against the real row services, the real file storage and the real size
 * cache. Every test starts from an empty logs index. The traces of the size pass are fresh, so that
 * the age pass leaves them alone, and the traces of the age pass are older than the maximum age.
 */
@Testcontainers(disabledWithoutDocker = true)
class LogsCleanUpScheduledTaskIntegrationTest {

  private static final Duration MAX_AGE = Duration.ofDays(30);

  private static final long OLD_BUCKET =
      Instant.now().minus(MAX_AGE).minus(Duration.ofDays(1)).toEpochMilli();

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
  void nothingIsDeletedWhileTheStoredLogsAreUnderTheLimit(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      SpanRowService spanRowService = ctx.getBean(SpanRowService.class);
      storeFreshRootSpan(spanRowService, "t1", "s1");
      Path file = traceFile("t1", "t1", 100);

      List<LogEvent> events =
          captureTaskLogEvents(() -> newTask(ctx, StorageSize.sizeBytes(file) + 1).cleanup());

      assertNotNull(spanRowService.findById("s1"));
      assertTrue(Files.exists(file));
      assertTrue(events.isEmpty(), "nothing deleted, nothing logged");
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void sizePassDeletesTheWholeOldestPageOfTracesAndTheirFiles(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      SpanRowService spanRowService = ctx.getBean(SpanRowService.class);
      Path ballast = Files.write(basePath.resolve("ballast"), new byte[100]);
      for (int traceNo = 1; traceNo <= 3; traceNo++) {
        storeFreshRootSpan(spanRowService, "t" + traceNo, "s" + traceNo);
        traceFile("t" + traceNo, "t" + traceNo, 100);
      }
      // The limit is crossed as soon as the oldest trace is gone
      long limit = StorageSize.sizeBytes(ballast) + 100 - 1;

      List<LogEvent> events = captureTaskLogEvents(() -> newTask(ctx, limit).cleanup());

      // The whole page is deleted, also the traces behind the one which crossed the limit
      assertNull(spanRowService.findById("s1"));
      assertNull(spanRowService.findById("s2"));
      assertNull(spanRowService.findById("s3"));
      assertFalse(Files.exists(storedFile("t3", "t3")));
      assertTrue(Files.exists(ballast), "a file of no trace is not touched by the size pass");
      String message = summaryMessage(events);
      assertTrue(message.contains("deleted 3 traces"), message);
      assertTrue(message.contains(FileUtils.byteCountToDisplaySize(300)), message);
      assertTrue(message.matches(".*took \\d+ ms.*"), message);
      assertTrue(message.matches(".*\\(\\d+/sec traces, \\d+/sec bytes\\).*"), message);
    }
  }

  /**
   * Regression test of a production incident: every run started from the same stale cached size and
   * deleted the same over-the-limit amount again, until the database was empty and all stored logs
   * were gone. The second run must start from the size the first run freed.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void secondRunKeepsTheTracesTheFirstRunDidNotHaveToDelete(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      SpanRowService spanRowService = ctx.getBean(SpanRowService.class);
      Path ballast = Files.write(basePath.resolve("ballast"), new byte[100]);
      // One page holds 500 traces: the oldest trace carries the file, the page after it holds one
      // trace which must survive both runs
      for (int traceNo = 1; traceNo <= 501; traceNo++) {
        storeFreshRootSpan(
            spanRowService, "t%04d".formatted(traceNo), "s%04d".formatted(traceNo), traceNo);
      }
      Path oldestTraceFile = traceFile("t0001", "t0001", 100);
      long limit = StorageSize.sizeBytes(ballast) + StorageSize.sizeBytes(oldestTraceFile) - 1;
      LogsCleanUpScheduledTaskImpl task = newTask(ctx, limit);

      task.cleanup();
      task.cleanup();

      assertEquals(
          1,
          countRows(ctx, "spans"),
          "only the trace behind the first page is left, after both runs");
      assertNotNull(spanRowService.findById("s0501"));
      assertNull(spanRowService.findById("s0001"));
      assertFalse(Files.exists(oldestTraceFile));
      assertTrue(Files.exists(ballast));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void agePassDeletesOldTracesWithTheirRowsAndFilesAndKeepsFreshOnes(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      SpanRowService spanRowService = ctx.getBean(SpanRowService.class);
      ExceptionHashRowService hashService = ctx.getBean(ExceptionHashRowService.class);
      ExceptionInstanceRowService instanceService = ctx.getBean(ExceptionInstanceRowService.class);
      ExceptionHashRow hash = hashService.create(hashRow());
      long old = System.currentTimeMillis() - MAX_AGE.toMillis() - Duration.ofDays(1).toMillis();
      storeRootSpan(spanRowService, "old1", "oldspan1", old);
      storeRootSpan(spanRowService, "old2", "oldspan2", old + 1);
      storeRootSpan(spanRowService, "fresh", "freshspan", System.currentTimeMillis());
      for (String traceId : List.of("old1", "old2", "fresh")) {
        traceFile(traceId, traceId, 10);
        instanceService.create(instance(hash.getId(), traceId));
      }

      newTask(ctx, Long.MAX_VALUE).cleanup();

      assertNull(spanRowService.findById("oldspan1"));
      assertNull(spanRowService.findById("oldspan2"));
      assertFalse(Files.exists(storedFile("old2", "old2")));
      assertNotNull(spanRowService.findById("freshspan"));
      assertTrue(Files.exists(storedFile("fresh", "fresh")));
      assertEquals(
          List.of("fresh"),
          LogsIndexTestContext.jdbcTemplate(ctx)
              .queryForList(
                  """
                      SELECT DISTINCT trace_id
                      FROM exception_instances
                      """,
                  String.class));
      assertNotNull(hashService.findById(hash.getId()), "the hash is shared by other traces");
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void orphanSweepRemovesAgedFilesOfUnknownTracesAndKeepsTheRest(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      SpanRowService spanRowService = ctx.getBean(SpanRowService.class);
      // A trace known to the database only through a child span: the passes never page it
      SpanRow child = new SpanRow();
      child.setId("knownkid");
      child.setTraceId("known");
      child.setParentSpanId("knownroot");
      child.setStartedAt(System.currentTimeMillis());
      child.setFinishedAt(System.currentTimeMillis());
      child.setBucket(OLD_BUCKET);
      child.setServiceName("it-service");
      child.setServiceVersion("1.0");
      spanRowService.create(child);
      child.setId("flatkid");
      child.setTraceId("flat-known");
      spanRowService.create(child);
      Path ballast = Files.write(basePath.resolve("ballast"), new byte[100]);
      Path orphan = traceFile("orphan1", "orphan1", 10);
      // A shard file "{traceId}_{n}" of a trace which does not exist in the database
      Path orphanShard = traceFile("oldtrace", "oldtrace_2", 10);
      // A file of the flat layout, directly under the storage root
      Path flatOrphan = Files.write(basePath.resolve("flat-orphan"), new byte[10]);
      // A fresh file may belong to a trace whose rows are not written yet
      Path fresh = traceFile("fresh", "fresh", 10);
      Path known = traceFile("known", "known", 10);
      Path flatKnown = Files.write(basePath.resolve("flat-known"), new byte[10]);
      for (Path aged : List.of(orphan, orphanShard, flatOrphan, known, flatKnown)) {
        age(aged);
      }

      newTask(ctx, StorageSize.sizeBytes(ballast) - 1).cleanup();

      assertFalse(Files.exists(orphan));
      assertFalse(Files.exists(orphanShard));
      assertFalse(Files.exists(flatOrphan));
      assertTrue(Files.exists(fresh), "a fresh file may still get its trace");
      assertTrue(Files.exists(known), "the trace still exists in the database");
      assertTrue(Files.exists(flatKnown), "the trace still exists in the database");
      assertTrue(Files.exists(ballast), "a fresh file is never an orphan");
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void failedDeletionOfOneTracesFilesDoesNotAbortTheRestOfThePage(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      SpanRowService spanRowService = ctx.getBean(SpanRowService.class);
      Files.write(basePath.resolve("ballast"), new byte[1_100]);
      storeFreshRootSpan(spanRowService, "t1", "s1", 1);
      storeFreshRootSpan(spanRowService, "t2", "s2", 2);
      // A non-empty directory in place of a shard file cannot be deleted
      Path undeletable = traceFile("t1", "t1_0", 0);
      Files.delete(undeletable);
      Files.createDirectories(undeletable.resolve("locked"));
      traceFile("t2", "t2", 100);

      List<LogEvent> events = captureTaskLogEvents(() -> newTask(ctx, 1_099).cleanup());

      assertNull(spanRowService.findById("s1"), "the rows of the whole page are deleted first");
      assertNull(spanRowService.findById("s2"));
      assertTrue(Files.exists(undeletable), "the files of the failed trace stay");
      assertFalse(Files.exists(storedFile("t2", "t2")));
      // The failed trace is logged as a warning; the summary counts it among the traces whose
      // rows are gone, but only the bytes really freed
      String summary = summaryMessage(events);
      assertTrue(summary.contains("deleted 2 traces"), summary);
      assertTrue(summary.contains("100 bytes"), summary);
    }
  }

  /** Builds the application context of the given database on an empty logs index. */
  private AnnotationConfigApplicationContext emptyIndex(String profile) {
    AnnotationConfigApplicationContext ctx = logsIndex.buildContext(profile, basePath.toString());
    LogsIndexTestContext.deleteStoredRows(ctx);
    return ctx;
  }

  private LogsCleanUpScheduledTaskImpl newTask(
      AnnotationConfigApplicationContext ctx, long maxSizeBytes) {
    return new LogsCleanUpScheduledTaskImpl(
        ctx.getBean(SpanRowService.class),
        ctx.getBean(StoredLogsService.class),
        ctx.getBean(LogLinesIoService.class),
        ctx.getBean(StoredLogsSizeCache.class),
        MAX_AGE,
        maxSizeBytes,
        basePath.toString());
  }

  /** Stores the root span of a trace which is younger than the maximum age. */
  private static void storeFreshRootSpan(SpanRowService service, String traceId, String spanId) {
    storeFreshRootSpan(service, traceId, spanId, 0);
  }

  /** Stores the root span of a fresh trace; {@code order} makes traces sortable by their end. */
  private static void storeFreshRootSpan(
      SpanRowService service, String traceId, String spanId, int order) {
    storeRootSpan(service, traceId, spanId, System.currentTimeMillis() + order);
  }

  private static void storeRootSpan(
      SpanRowService service, String traceId, String spanId, long finishedAt) {
    SpanRow row = new SpanRow();
    row.setId(spanId);
    row.setTraceId(traceId);
    row.setParentSpanId(null);
    row.setStartedAt(finishedAt - 1);
    row.setFinishedAt(finishedAt);
    row.setBucket(OLD_BUCKET);
    row.setServiceName("it-service");
    row.setServiceVersion("1.0");
    row.setAction("cleanup-action");
    service.create(row);
  }

  private static ExceptionHashRow hashRow() {
    ExceptionHashRow ret = new ExceptionHashRow();
    ret.setExceptionHash("hash-of-cleanup-exception");
    ret.setStackTraceExample("exception-stack");
    ret.setMessageChainExample("exception-message");
    ret.setLastSeenAt(System.currentTimeMillis());
    return ret;
  }

  private static ExceptionInstanceRow instance(long exceptionId, String traceId) {
    ExceptionInstanceRow ret = new ExceptionInstanceRow();
    ret.setExceptionId(exceptionId);
    ret.setSeenAt(System.currentTimeMillis());
    ret.setTraceId(traceId);
    ret.setSpanId(traceId + "span");
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");
    ret.setAction("cleanup-action");
    return ret;
  }

  /** Writes a file of the trace where the file storage keeps the traces of the old bucket. */
  private Path traceFile(String traceId, String fileName, int bytes) throws IOException {
    Files.createDirectories(
        LogLinesIoServiceFileBasedImpl.bucketDir(basePath.toString(), traceId, OLD_BUCKET));
    return Files.write(storedFile(traceId, fileName), new byte[bytes]);
  }

  /** Returns the path where the file storage keeps the given file of the trace. */
  private Path storedFile(String traceId, String fileName) {
    return LogLinesIoServiceFileBasedImpl.bucketDir(basePath.toString(), traceId, OLD_BUCKET)
        .resolve(fileName);
  }

  /**
   * Returns the message of the summary record, the single record which starts with {@code Cleanup
   * deleted} and which a run writes only when it deleted something.
   */
  private static String summaryMessage(List<LogEvent> events) {
    List<String> summaries =
        events.stream()
            .map(event -> event.getMessage().getFormattedMessage())
            .filter(message -> message.startsWith("Cleanup deleted"))
            .toList();
    assertEquals(1, summaries.size(), "one cleanup run writes exactly one summary: " + events);
    return summaries.get(0);
  }

  /** Sets the file's modification time beyond the maximum age. */
  private static void age(Path file) throws IOException {
    Files.setLastModifiedTime(
        file, FileTime.fromMillis(System.currentTimeMillis() - MAX_AGE.toMillis() - 60_000));
  }

  private static int countRows(AnnotationConfigApplicationContext ctx, String table) {
    return LogsIndexTestContext.jdbcTemplate(ctx)
        .queryForObject(
            """
                SELECT COUNT(*)
                FROM %s
                """
                .formatted(table),
            Integer.class);
  }

  /** Attaches a capturing appender to the logger of the task, runs the action and detaches it. */
  private static List<LogEvent> captureTaskLogEvents(Runnable action) {
    Logger logger = (Logger) LogManager.getLogger(LogsCleanUpScheduledTaskImpl.class);
    Level originalLevel = logger.getLevel();
    CapturingAppender appender = new CapturingAppender();
    logger.addAppender(appender);
    logger.setLevel(Level.INFO);
    try {
      action.run();
    } finally {
      logger.removeAppender(appender);
      logger.setLevel(originalLevel);
    }
    return appender.events;
  }

  /** Captures log events emitted through the log4j2 core logger the task logs into. */
  private static final class CapturingAppender extends AbstractAppender {
    private final List<LogEvent> events = new ArrayList<>();

    private CapturingAppender() {
      super("testCapturingAppender", null, null, true, Property.EMPTY_ARRAY);
      start();
    }

    @Override
    public void append(LogEvent event) {
      events.add(event.toImmutable());
    }
  }
}
