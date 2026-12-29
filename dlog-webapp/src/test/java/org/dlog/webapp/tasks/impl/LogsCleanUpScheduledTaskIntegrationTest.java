package org.dlog.webapp.tasks.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.io.FileUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.FileShardTestSupport;
import org.dlog.webapp.LogsIndexTestContext;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.dao.FileShardBlockRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.FileShardBlockRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.FileShard;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.StoredLogsService;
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

  private static final Gson GSON = new Gson();

  /**
   * Holds settings which make the file shards small enough to be closed within a test, with one
   * processing shard so that every trace writes to the same open file shard.
   */
  private static final Map<String, Object> SMALL_FILE_SHARDS =
      Map.of(
          "logs-persist.shards", "1",
          "logdata.storage.shard-max-size", "2 KB",
          "logdata.storage.block-raw-size", "1 KB");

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
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile, SMALL_FILE_SHARDS)) {
      LogLinesIoService io = ctx.getBean(LogLinesIoService.class);
      SpanRowService spanRowService = ctx.getBean(SpanRowService.class);
      storeLines(io, "t1", 20);
      storeFreshRootSpan(spanRowService, "t1", "s1");
      long limit = storedSize() + 1;

      List<LogEvent> events = captureTaskLogEvents(() -> newTask(ctx, limit).cleanup());

      assertNotNull(spanRowService.findById("s1"));
      assertEquals(1, fileShards(io).size(), "the file shard of the trace must stay");
      assertTrue(events.isEmpty(), "nothing deleted, nothing logged");
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void sizePassDeletesTheOldestFileShardWithTheTracesStoredOnlyInIt(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile, SMALL_FILE_SHARDS)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      LogLinesIoService io = ctx.getBean(LogLinesIoService.class);
      SpanRowService spanRowService = ctx.getBean(SpanRowService.class);
      // The lines of the first two traces fill one block of the first shard; the lines of the third
      // trace close several shards, so it also has lines in later shards
      persistLines(persister, "small", 1);
      persistLines(persister, "filler", 20);
      persistLines(persister, "big", 400);
      List<FileShard> fileShards = fileShards(io);
      FileShard oldestFileShard = fileShards.get(0);
      assertTrue(fileShards.size() >= 3);
      assertFalse(io.isFileShardOpen(oldestFileShard));
      assertTrue(io.findFileShardsOfTraces(List.of("big")).get("big").size() >= 2);
      long oldestFileShardSize = StorageSize.sizeBytes(shardFile(oldestFileShard));
      // The limit is reached as soon as the oldest shard is gone
      long limit = storedSize() - oldestFileShardSize;

      List<LogEvent> events = captureTaskLogEvents(() -> newTask(ctx, limit).cleanup());

      // The oldest shard is gone with its directory rows, and so are the traces stored only in it;
      // the trace which also has lines in later shards keeps its rows and its blocks
      assertFalse(Files.exists(shardFile(oldestFileShard)));
      assertEquals(0, countShardRows(ctx, oldestFileShard));
      assertNull(spanRowService.findById("small"));
      assertNull(spanRowService.findById("filler"));
      assertNotNull(spanRowService.findById("big"));
      assertTrue(fileShards.stream().skip(1).allMatch(shard -> Files.exists(shardFile(shard))));
      String summary = summaryMessage(events);
      assertTrue(summary.contains("deleted 2 traces and 1 file shards"), summary);
      assertTrue(summary.contains(FileUtils.byteCountToDisplaySize(oldestFileShardSize)), summary);
      // The lines of the remaining shards are still read, and the deleted shard is skipped
      List<String> bigLines = messagesOf(io, "big");
      assertFalse(bigLines.isEmpty());
      assertTrue(bigLines.size() < 400, bigLines.toString());
      assertEquals("line 399", bigLines.get(bigLines.size() - 1));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void agePassDeletesAnOldFileShardAndKeepsTheRowsOfItsTraces(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile, SMALL_FILE_SHARDS)) {
      LogLinesIoService io = ctx.getBean(LogLinesIoService.class);
      SpanRowService spanRowService = ctx.getBean(SpanRowService.class);
      // A shard of a date which ended more than the maximum age ago, holding the lines of the first
      // trace; the lines of the second trace go to the open shard of today
      FileShard oldFileShard =
          fileShard(LocalDate.now(ZoneOffset.UTC).minusDays(MAX_AGE.toDays() + 2), 0);
      Path oldFileShardFile = writeShardFile(ctx, oldFileShard, "t1", "line 0", "line 1");
      FileShard openFileShard = storeLines(io, "t2", 20);
      storeFreshRootSpan(spanRowService, "t1", "s1");
      storeFreshRootSpan(spanRowService, "t2", "s2");

      List<LogEvent> events = captureTaskLogEvents(() -> newTask(ctx, Long.MAX_VALUE).cleanup());

      // The old shard is gone with its directory rows and its date folder; the rows of its trace
      // are fresh and stay
      assertFalse(Files.exists(oldFileShardFile));
      assertFalse(Files.exists(basePath.resolve(oldFileShard.getDate().toString())));
      assertEquals(0, countShardRows(ctx, oldFileShard));
      assertNotNull(spanRowService.findById("s1"));
      assertNotNull(spanRowService.findById("s2"));
      assertTrue(summaryMessage(events).contains("deleted 0 traces and 1 file shards"));
      assertTrue(Files.exists(shardFile(openFileShard)));
      // The reader skips the shard which is gone, without an exception
      assertEquals(List.of(), messagesOf(io, "t1"));
      List<String> t2Lines = messagesOf(io, "t2");
      assertEquals("line 19", t2Lines.get(t2Lines.size() - 1));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void openFileShardIsNeverDeletedByTheSizePass(String db, String profile) throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile, SMALL_FILE_SHARDS)) {
      LogLinesIoService io = ctx.getBean(LogLinesIoService.class);
      FileShard openFileShard = storeLines(io, "t1", 20);
      assertEquals(List.of(openFileShard), fileShards(io));

      // The limit is below the size of the only shard, which is open
      newTask(ctx, 1).cleanup();

      assertTrue(Files.exists(shardFile(openFileShard)));
    }
  }

  /**
   * Regression test of a production incident: every run started from the same stale cached size and
   * deleted the same over-the-limit amount again, until the database was empty and all stored logs
   * were gone. The second run must start from the size the first run freed.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void secondRunKeepsTheFileShardsTheFirstRunDidNotHaveToDelete(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile, SMALL_FILE_SHARDS)) {
      LogLinesIoService io = ctx.getBean(LogLinesIoService.class);
      storeLines(io, "t1", 400);
      List<FileShard> fileShards = fileShards(io);
      FileShard oldestFileShard = fileShards.get(0);
      assertTrue(fileShards.size() >= 3);
      // The limit is reached as soon as the oldest shard is gone
      long limit = storedSize() - StorageSize.sizeBytes(shardFile(oldestFileShard));
      LogsCleanUpScheduledTaskImpl task = newTask(ctx, limit);

      task.cleanup();
      task.cleanup();

      assertFalse(Files.exists(shardFile(oldestFileShard)));
      assertEquals(fileShards.size() - 1, fileShards(io).size(), "only the oldest shard is gone");
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void agePassDeletesOldTracesWithTheirRowsAndKeepsFreshOnes(String db, String profile)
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
        instanceService.create(instance(hash.getId(), traceId));
      }

      newTask(ctx, Long.MAX_VALUE).cleanup();

      assertNull(spanRowService.findById("oldspan1"));
      assertNull(spanRowService.findById("oldspan2"));
      assertNotNull(spanRowService.findById("freshspan"));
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
  void failedDeletionOfOneFileShardDoesNotAbortTheRestOfTheRun(String db, String profile)
      throws Exception {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile, SMALL_FILE_SHARDS)) {
      LogLinesIoService io = ctx.getBean(LogLinesIoService.class);
      storeLines(io, "t1", 400);
      List<FileShard> fileShards = fileShards(io);
      FileShard oldestFileShard = fileShards.get(0);
      FileShard secondFileShard = fileShards.get(1);
      assertTrue(fileShards.size() >= 3);
      // A non-empty directory in place of the oldest shard file cannot be deleted
      Path undeletable = shardFile(oldestFileShard);
      Files.delete(undeletable);
      Files.createDirectories(undeletable.resolve("locked"));
      // The size cache still counts the shard whose file was replaced, and the limit is reached as
      // soon as the shard after it is gone
      long limit =
          ctx.getBean(StoredLogsSizeCache.class).get().getSizeBytes()
              - StorageSize.sizeBytes(shardFile(secondFileShard));

      List<LogEvent> events = captureTaskLogEvents(() -> newTask(ctx, limit).cleanup());

      // The rows of the failed shard are gone, as they go first; the shard after it is deleted,
      // which brings the stored logs under the limit
      assertEquals(0, countShardRows(ctx, oldestFileShard));
      assertTrue(Files.isDirectory(undeletable), "the shard which cannot be deleted stays");
      assertFalse(Files.exists(shardFile(secondFileShard)));
      String summary = summaryMessage(events);
      assertTrue(summary.contains("and 1 file shards"), summary);
      assertTrue(
          events.stream()
              .anyMatch(
                  event ->
                      event.getLevel().equals(Level.WARN)
                          && event
                              .getMessage()
                              .getFormattedMessage()
                              .startsWith("Failed to delete file shard")),
          events.toString());
    }
  }

  /** Builds the application context of the given database on an empty logs index. */
  private AnnotationConfigApplicationContext emptyIndex(String profile) {
    return emptyIndex(profile, Map.of());
  }

  /**
   * Builds the application context of the given database on an empty logs index, with the given
   * application properties on top of the defaults.
   */
  private AnnotationConfigApplicationContext emptyIndex(
      String profile, Map<String, Object> applicationProperties) {
    AnnotationConfigApplicationContext ctx =
        logsIndex.buildContext(profile, basePath.toString(), applicationProperties);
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
        maxSizeBytes);
  }

  /** Stores the root span of a trace which is younger than the maximum age. */
  private static void storeFreshRootSpan(SpanRowService service, String traceId, String spanId) {
    storeRootSpan(service, traceId, spanId, System.currentTimeMillis());
  }

  private static void storeRootSpan(
      SpanRowService service, String traceId, String spanId, long finishedAt) {
    SpanRow row = new SpanRow();
    row.setId(spanId);
    row.setTraceId(traceId);
    row.setParentSpanId(null);
    row.setStartedAt(finishedAt - 1);
    row.setFinishedAt(finishedAt);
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

  private static FileShard fileShard(LocalDate date, int index) {
    FileShard ret = new FileShard();
    ret.setDate(date);
    ret.setIndex(index);
    return ret;
  }

  /**
   * Writes the lines of the trace as one block of the file shard by hand, with its row in the block
   * directory, the way the storage would have written it on the date of the shard.
   */
  private Path writeShardFile(
      AnnotationConfigApplicationContext ctx,
      FileShard fileShard,
      String traceId,
      String... messages)
      throws IOException {
    Path file = shardFile(fileShard);
    Files.createDirectories(file.getParent());
    String lines =
        Stream.of(messages)
            .map(message -> jsonLine(traceId, message))
            .collect(Collectors.joining());
    try (GZIPOutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
      out.write(lines.getBytes(StandardCharsets.UTF_8));
    }
    FileShardBlockRow block = new FileShardBlockRow();
    block.setFileShardDate(fileShard.getDate());
    block.setFileShardIndex(fileShard.getIndex());
    block.setBlockOffset(0);
    block.setCompressedSize((int) Files.size(file));
    block.setTraceId(traceId);
    ctx.getBean(FileShardBlockRowService.class).create(block);
    return file;
  }

  private static String jsonLine(String traceId, String message) {
    LogEventData event = new LogEventData();
    event.setTraceId(traceId);
    event.setSpanId(traceId);
    event.setTimeStamp(System.currentTimeMillis());
    event.setServiceName("it-service");
    event.setServiceVersion("1.0");
    event.setMessage(message);
    return GSON.toJson(event) + "\n";
  }

  /** Persists the lines of the trace through the persister, the way the application stores them. */
  private static void persistLines(LogsPersistService persister, String traceId, int count) {
    for (int i = 0; i < count; i++) {
      persister.persist(event(traceId, i));
    }
  }

  /**
   * Appends the lines of the trace to the file shards through the storage, without storing span
   * rows.
   *
   * @return the file shard the last line went to
   */
  private static FileShard storeLines(LogLinesIoService io, String traceId, int count) {
    for (int i = 0; i < count; i++) {
      io.persistLogEvent(event(traceId, i));
    }
    List<FileShard> fileShardsOfToday = io.findFileShards(LocalDate.now(ZoneOffset.UTC));
    return fileShardsOfToday.get(fileShardsOfToday.size() - 1);
  }

  private static LogEventData event(String traceId, int index) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(traceId);
    ret.setSpanId(traceId);
    ret.setTimeStamp(System.currentTimeMillis());
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");
    ret.setMessage("line " + index);
    return ret;
  }

  /** Returns the file shards which the storage folder holds, over all dates. */
  private static List<FileShard> fileShards(LogLinesIoService io) {
    List<FileShard> ret = new ArrayList<>();
    for (LocalDate date : io.findFileShardDates()) {
      ret.addAll(io.findFileShards(date));
    }
    return ret;
  }

  /** Returns the file of the shard under the storage folder of the test. */
  private Path shardFile(FileShard fileShard) {
    return FileShardTestSupport.shardFile(basePath, fileShard);
  }

  /** Returns the sum of the sizes of the files in the storage folder. */
  private long storedSize() throws IOException {
    try (Stream<Path> files = Files.walk(basePath)) {
      return files.filter(Files::isRegularFile).mapToLong(StorageSize::sizeBytes).sum();
    }
  }

  /** Returns the number of rows of the block directory which refer to the shard. */
  private static int countShardRows(AnnotationConfigApplicationContext ctx, FileShard fileShard) {
    return LogsIndexTestContext.jdbcTemplate(ctx)
        .queryForObject(
            """
                SELECT COUNT(*)
                FROM file_shard_blocks
                WHERE file_shard_date = ? AND file_shard_index = ?
                """,
            Integer.class,
            fileShard.getDate(),
            fileShard.getIndex());
  }

  /** Returns the messages of the lines of the trace which the storage still holds. */
  private static List<String> messagesOf(LogLinesIoService io, String traceId) {
    List<String> ret = new ArrayList<>();
    io.pump(traceId, event -> ret.add(event.getMessage()) && true);
    return ret;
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
