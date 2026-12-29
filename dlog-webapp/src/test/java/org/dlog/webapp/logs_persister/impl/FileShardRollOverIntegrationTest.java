package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.FileShardTestSupport;
import org.dlog.webapp.LogsIndexTestContext;
import org.dlog.webapp.db.dao.FileShardBlockRowService;
import org.dlog.webapp.db.rows.FileShardBlockRow;
import org.dlog.webapp.logs_persister.FileShard;
import org.dlog.webapp.logs_persister.FileShardBlockDirectory;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.StoredLogsService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Checks on the real schema how the block directory locates the lines of a trace: every block which
 * is written records one row per trace which has lines in it, and the reader finds the lines of a
 * trace across every file shard they went to. The traces are stored through the real persister,
 * with file shards small enough to be closed within a test and one processing shard, so that every
 * trace writes to the same open file shard.
 */
@Testcontainers(disabledWithoutDocker = true)
class FileShardRollOverIntegrationTest {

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
  void pendingLinesAreReadableAtOnceAndNotInTheDirectoryYet(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      LogLinesIoService io = ctx.getBean(LogLinesIoService.class);

      // WHEN: a trace with a few lines is persisted, which stay pending
      persistLines(persister, "t1", 3);

      // THEN: the directory holds no row for the trace yet, so the trace is located in the open
      // file shard of the processing shard only, which holds its pending lines...
      assertTrue(blocksOf(ctx, "t1").isEmpty());
      assertEquals(
          Map.of("t1", List.of(openFileShard(io))), io.findFileShardsOfTraces(List.of("t1")));
      // ...and its lines are readable at once, in the order they were persisted
      assertEquals(List.of("line 0", "line 1", "line 2"), messagesOf(ctx, "t1"));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void tracesOfAWrittenBlockAreRecordedOnceEach(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      LogLinesIoService io = ctx.getBean(LogLinesIoService.class);
      FileShardBlockDirectory directory = ctx.getBean(FileShardBlockDirectory.class);

      // WHEN: three traces have lines in the same pending blocks, and enough lines are persisted
      // to write several blocks
      for (int i = 0; i < 30; i++) {
        for (String traceId : List.of("a", "b", "c")) {
          persister.persist(event(traceId, "line " + i));
        }
      }

      // THEN: every written block of every file shard names each of the traces once, and nothing
      // else
      List<FileShard> fileShardsWithBlocks = new ArrayList<>();
      int writtenBlocks = 0;
      for (FileShard fileShard : io.findFileShards(LocalDate.now(Clock.systemUTC()))) {
        if (!directory.findBlocks(fileShard).isEmpty()) {
          fileShardsWithBlocks.add(fileShard);
        }
        writtenBlocks += directory.findBlocks(fileShard).size();
      }
      assertTrue(writtenBlocks >= 2, "the lines must have filled more than one block");
      List<FileShardBlockRow> rows = blocksOf(ctx, "a", "b", "c", "never-stored");
      assertEquals(writtenBlocks * 3, rows.size());
      for (FileShardBlockRow row : rows) {
        List<String> tracesOfBlock =
            rows.stream()
                .filter(
                    other ->
                        other.getBlockOffset() == row.getBlockOffset()
                            && other.getFileShardIndex() == row.getFileShardIndex())
                .map(FileShardBlockRow::getTraceId)
                .sorted()
                .toList();
        assertEquals(List.of("a", "b", "c"), tracesOfBlock);
      }
      // ...and the traces are found in exactly the file shards which hold their blocks and in the
      // open file shard, which holds their pending lines; a trace without lines is found in the
      // open file shard only, because the traces share one processing shard
      FileShard openFileShard = openFileShard(io);
      List<FileShard> expectedFileShards = new ArrayList<>(fileShardsWithBlocks);
      if (!expectedFileShards.contains(openFileShard)) {
        expectedFileShards.add(openFileShard);
      }
      assertEquals(
          Map.of(
              "a", expectedFileShards,
              "b", expectedFileShards,
              "c", expectedFileShards,
              "never-stored", List.of(openFileShard)),
          io.findFileShardsOfTraces(List.of("a", "b", "c", "never-stored")));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void traceWhichOutlivesItsFileShardsIsReadThroughEveryOneOfThem(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      LogLinesIoService io = ctx.getBean(LogLinesIoService.class);

      // WHEN: a trace with enough lines to close several file shards is persisted
      persistLines(persister, "big", 400);

      // THEN: the directory lists the file shards of the trace in the order of their creation,
      // with the open one last...
      List<FileShard> fileShards = io.findFileShardsOfTraces(List.of("big")).get("big");
      assertTrue(fileShards.size() >= 2, fileShards.toString());
      FileShard openFileShard = fileShards.get(fileShards.size() - 1);
      for (int i = 1; i < fileShards.size(); i++) {
        assertTrue(
            fileShards.get(i - 1).getIndex() < fileShards.get(i).getIndex(),
            "the file shards must be listed in the order of their creation: " + fileShards);
      }
      assertTrue(io.isFileShardOpen(openFileShard));
      for (FileShard closedFileShard : fileShards.subList(0, fileShards.size() - 1)) {
        assertFalse(io.isFileShardOpen(closedFileShard));
      }
      // ...every shard lies in the folder of the first two digits of its index...
      for (FileShard fileShard : fileShards) {
        assertTrue(Files.isRegularFile(shardFile(fileShard)), fileShard.toString());
      }
      // ...and every line is read back in the order it was persisted, across all the shards
      List<String> expectedMessages = new ArrayList<>();
      for (int i = 0; i < 400; i++) {
        expectedMessages.add("line " + i);
      }
      assertEquals(expectedMessages, messagesOf(ctx, "big"));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void deleteIndexRowsRemovesTheBlocksOfTheTraceToo(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyIndex(profile)) {
      LogsPersistService persister = ctx.getBean(LogsPersistService.class);
      persistLines(persister, "big", 400);
      persistLines(persister, "small", 5);
      assertFalse(blocksOf(ctx, "big").isEmpty());

      ctx.getBean(StoredLogsService.class).deleteIndexRows(List.of("big"));

      assertEquals(List.of(), blocksOf(ctx, "big"));
      assertNotNull(blocksOf(ctx, "small"));
    }
  }

  /** Persists the lines of the trace through the persister, the way the application stores them. */
  private static void persistLines(LogsPersistService persister, String traceId, int count) {
    for (int i = 0; i < count; i++) {
      persister.persist(event(traceId, "line " + i));
    }
  }

  private static LogEventData event(String traceId, String message) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(traceId);
    ret.setSpanId(traceId);
    ret.setTimeStamp(System.currentTimeMillis());
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");
    ret.setMessage(message);
    return ret;
  }

  /** Returns the one file shard of today which is open for writing. */
  private static FileShard openFileShard(LogLinesIoService io) {
    List<FileShard> fileShards = io.findFileShards(LocalDate.now(Clock.systemUTC()));
    List<FileShard> openFileShards = fileShards.stream().filter(io::isFileShardOpen).toList();
    assertEquals(1, openFileShards.size(), fileShards.toString());
    return openFileShards.get(0);
  }

  /** Returns the directory rows which say in which blocks the traces have lines. */
  private static List<FileShardBlockRow> blocksOf(ApplicationContext ctx, String... traceIds) {
    return ctx.getBean(FileShardBlockRowService.class).findBlocksOfTraces(List.of(traceIds));
  }

  /** Returns the messages of the lines of the trace which the storage holds. */
  private static List<String> messagesOf(ApplicationContext ctx, String traceId) {
    List<String> ret = new ArrayList<>();
    ctx.getBean(LogLinesIoService.class)
        .pump(traceId, event -> ret.add(event.getMessage()) && true);
    return ret;
  }

  private Path shardFile(FileShard fileShard) {
    return FileShardTestSupport.shardFile(basePath, fileShard);
  }

  /** Builds the application context of the given database on an empty logs index. */
  private AnnotationConfigApplicationContext emptyIndex(String profile) {
    AnnotationConfigApplicationContext ctx =
        logsIndex.buildContext(profile, basePath.toString(), SMALL_FILE_SHARDS);
    LogsIndexTestContext.deleteStoredRows(ctx);
    return ctx;
  }
}
