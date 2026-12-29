package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.FileShardTestSupport;
import org.dlog.webapp.db.rows.FileShardBlockRow;
import org.dlog.webapp.logs_persister.FileShard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies that {@link LogLinesIoServiceShardFilesImpl} stores the lines of every trace in file
 * shards and reads them back through the block directory: pending lines come from memory, written
 * blocks from the file, in the order in which the lines were persisted. One processing shard is
 * used, so all traces share one open file shard.
 */
class LogLinesIoServiceShardFilesImplTest {
  /** Long enough for a block to be written by its size only. */
  private static final Duration LONG_PENDING_AGE = Duration.ofMinutes(10);

  private static final int BLOCK_RAW_SIZE = 1024;

  /** Large enough for the tests which do not exercise the rollover to stay in one file shard. */
  private static final long LARGE_FILE_SHARD_MAX_SIZE = 1024 * 1024;

  private static final Duration POLLING_PERIOD = Duration.ofMillis(50);

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 29);

  private static final Gson gson = new GsonBuilder().create();

  @TempDir Path tempDir;

  private final InMemoryFileShardBlockDirectory blockDirectory =
      new InMemoryFileShardBlockDirectory();
  private final List<Long> persistedBlockSizes = new CopyOnWriteArrayList<>();
  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-29T10:00:00Z"));
  private final List<LogLinesIoServiceShardFilesImpl> services = new ArrayList<>();

  @AfterEach
  void closeServices() {
    for (LogLinesIoServiceShardFilesImpl service : services) {
      service.close();
    }
  }

  @Test
  void persistedLineIsReadableImmediately() {
    // GIVEN
    LogLinesIoServiceShardFilesImpl io = newService();

    // WHEN: one line is persisted, which stays pending
    persist(io, "trace-a", "first");

    // THEN: it is readable without waiting for its block to be written
    assertEquals(List.of("first"), messages(io, "trace-a"));
    assertTrue(blockDirectory.rows().isEmpty());
  }

  @Test
  void batchedPersistKeepsTheLinesOfATraceInOrder() {
    // GIVEN: a batch with the events of two traces
    LogLinesIoServiceShardFilesImpl io = newService();
    List<LogEventData> batch = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      batch.add(event("trace-a", "span-a" + i, "a" + i));
      batch.add(event("trace-b", "span-b" + i, "b" + i));
    }

    // WHEN
    io.persistLogEvents(batch);

    // THEN: each trace reads its own lines in the order they were persisted
    assertEquals(List.of("a0", "a1", "a2", "a3", "a4"), messages(io, "trace-a"));
    assertEquals(List.of("b0", "b1", "b2", "b3", "b4"), messages(io, "trace-b"));
  }

  @Test
  void pumpJsonOffersTheStoredLinesAsRawJson() {
    // GIVEN
    LogLinesIoServiceShardFilesImpl io = newService();
    persist(io, "trace-a", "héllo");
    persist(io, "trace-b", "other trace");

    // WHEN
    List<String> lines = new ArrayList<>();
    io.pumpJson("trace-a", line -> lines.add(line) && true);

    // THEN: only the line of the trace, exactly as persisted
    assertEquals(List.of(gson.toJson(event("trace-a", "trace-a-span", "héllo"))), lines);
  }

  @Test
  void blockIsWrittenWhenItReachesItsRawSize() {
    // GIVEN
    LogLinesIoServiceShardFilesImpl io = newService();

    // WHEN: more lines are persisted than one block holds
    persist(io, "trace-a", 40);

    // THEN: a block was written to the file shard, one directory row per trace and block was
    // recorded, its size was reported and every line is readable
    List<FileShardBlockRow> blocks = blockDirectory.findBlocks(newestFileShard(io, TODAY));
    assertFalse(blocks.isEmpty());
    assertEquals(blocks.size(), blockDirectory.rows().size());
    long writtenBytes = blocks.stream().mapToLong(FileShardBlockRow::getCompressedSize).sum();
    assertEquals(writtenBytes, persistedBlockSizes.stream().mapToLong(Long::longValue).sum());
    assertEquals(writtenBytes, sizeOf(shardFile(newestFileShard(io, TODAY))));
    assertEquals(40, messages(io, "trace-a").size());
  }

  @Test
  void writtenBlocksAreReadFromTheFileByAServiceStartedLater() {
    // GIVEN: lines in written blocks and lines which are still pending in the first service
    LogLinesIoServiceShardFilesImpl io = newService();
    persist(io, "trace-a", 40);
    List<String> allMessages = messages(io, "trace-a");
    assertEquals(40, allMessages.size());

    // WHEN: a new service reads the trace from the same folder and directory
    LogLinesIoServiceShardFilesImpl ioAfterRestart = newService();
    List<String> messagesAfterRestart = messages(ioAfterRestart, "trace-a");

    // THEN: it reads the lines of the written blocks, in order, and none of the pending ones
    assertFalse(messagesAfterRestart.isEmpty());
    assertTrue(messagesAfterRestart.size() < allMessages.size());
    assertEquals(allMessages.subList(0, messagesAfterRestart.size()), messagesAfterRestart);
  }

  @Test
  void pendingBlockIsWrittenWhenNoLineArrivesForTheMaximumPendingAge() throws InterruptedException {
    // GIVEN: a service whose pending blocks are written after 200 ms
    LogLinesIoServiceShardFilesImpl io =
        newService(1024 * 1024, Duration.ofMillis(200), LARGE_FILE_SHARD_MAX_SIZE);

    // WHEN: a line is persisted and nothing else happens
    persist(io, "trace-a", "first");

    // THEN: the pending block is written on its own
    FileShard fileShard = newestFileShard(io, TODAY);
    await(
        () -> blockDirectory.findBlocks(fileShard).size() == 1,
        "the pending block was not written");
    assertEquals(List.of("first"), messages(io, "trace-a"));
  }

  @Test
  void pendingBlockIsWrittenWhenItsOldestLineIsTooOld() throws InterruptedException {
    // GIVEN: a service whose blocks are too large to be written by their size
    LogLinesIoServiceShardFilesImpl io =
        newService(1024 * 1024, Duration.ofMillis(200), LARGE_FILE_SHARD_MAX_SIZE);

    // WHEN: lines keep arriving, slower than the maximum pending age
    for (int i = 0; i < 20; i++) {
      persist(io, "trace-a", "line " + i);
      Thread.sleep(50);
    }

    // THEN: the oldest lines were written although new lines kept arriving
    FileShard fileShard = newestFileShard(io, TODAY);
    assertTrue(blockDirectory.findBlocks(fileShard).size() >= 2);
    assertEquals(20, messages(io, "trace-a").size());
  }

  @Test
  void fileShardIsClosedWhenItReachesItsMaxSize() throws IOException {
    // GIVEN: a service whose file shards are small
    LogLinesIoServiceShardFilesImpl io =
        newService(BLOCK_RAW_SIZE, LONG_PENDING_AGE, 2 * BLOCK_RAW_SIZE);

    // WHEN: more blocks are written than one file shard holds
    persist(io, "trace-a", 300);

    // THEN: further file shards were opened, every closed one is at least as large as the maximum,
    // the last line went to the only open one, and the lines of all shards read in order through
    // the directory
    List<FileShard> fileShards = io.findFileShards(TODAY);
    FileShard openFileShard = fileShards.get(fileShards.size() - 1);
    assertTrue(fileShards.size() >= 2);
    assertTrue(io.isFileShardOpen(openFileShard));
    for (FileShard closedFileShard : fileShards.subList(0, fileShards.size() - 1)) {
      assertFalse(io.isFileShardOpen(closedFileShard));
      assertTrue(sizeOf(shardFile(closedFileShard)) >= 2 * BLOCK_RAW_SIZE);
    }
    assertEquals(fileShards, io.findFileShardsOfTraces(List.of("trace-a")).get("trace-a"));
    List<String> messages = messages(io, "trace-a");
    assertEquals(300, messages.size());
    assertEquals("message 0", messages.get(0));
    assertEquals("message 299", messages.get(299));
  }

  @Test
  void fileShardLiesInTheFolderOfTheFirstTwoDigitsOfItsIndex() throws IOException {
    // GIVEN: a service whose every block closes its file shard
    LogLinesIoServiceShardFilesImpl io = newService(BLOCK_RAW_SIZE, LONG_PENDING_AGE, 1);

    // WHEN: enough lines are persisted to write more than fifteen blocks
    persist(io, "trace-a", 200);
    List<FileShard> fileShards = io.findFileShards(TODAY);

    // THEN: every index has its file, a single-digit index padded with a zero, and all files lie in
    // the folder of the first two digits of the index; the shards are listed by index, and their
    // lines read in that order
    assertTrue(fileShards.size() >= 15, fileShards.toString());
    for (int i = 0; i < fileShards.size(); i++) {
      assertEquals(i, fileShards.get(i).getIndex());
      String index = i < 10 ? "0" + i : Integer.toString(i);
      assertEquals(
          tempDir.resolve("2026-12-29").resolve(index.substring(0, 2)).resolve(index + ".log"),
          shardFile(fileShards.get(i)));
      assertTrue(Files.isRegularFile(shardFile(fileShards.get(i))));
    }
    List<String> messages = messages(io, "trace-a");
    assertEquals(200, messages.size());
    assertEquals("message 0", messages.get(0));
    assertEquals("message 199", messages.get(199));
  }

  @Test
  void threeDigitIndexLiesInTheFolderOfItsFirstTwoDigits() throws IOException {
    // GIVEN: files of shards with three-digit indexes, in the folder of their first two digits
    Path indexFolder = tempDir.resolve("2026-12-29/12");
    Files.createDirectories(indexFolder);
    Files.createFile(indexFolder.resolve("120.log"));
    Files.createFile(indexFolder.resolve("123.log"));
    LogLinesIoServiceShardFilesImpl io = newService();

    // WHEN / THEN: they are found by their indexes, and the next line goes to the next index
    assertEquals(
        List.of(fileShard(2026, 12, 29, 120), fileShard(2026, 12, 29, 123)),
        io.findFileShards(TODAY));
    persist(io, "trace-a", "first");
    assertEquals(124, newestFileShard(io, TODAY).getIndex());
  }

  @Test
  void fileShardIsClosedWhenTheDateChanges() {
    // GIVEN: a pending line shortly before midnight
    LogLinesIoServiceShardFilesImpl io = newService();
    clock.set(Instant.parse("2026-12-29T23:59:00Z"));
    persist(io, "trace-a", "before midnight");
    FileShard fileShardBeforeMidnight = newestFileShard(io, TODAY);

    // WHEN: the next line is persisted on the next day
    LocalDate nextDay = LocalDate.of(2026, 12, 30);
    clock.set(Instant.parse("2026-12-30T00:01:00Z"));
    persist(io, "trace-a", "after midnight");
    FileShard fileShardAfterMidnight = newestFileShard(io, nextDay);

    // THEN: the line goes to a shard of the new date, and the pending block was written to the old
    // one
    assertEquals(nextDay, fileShardAfterMidnight.getDate());
    assertEquals(0, fileShardAfterMidnight.getIndex());
    assertEquals(1, blockDirectory.findBlocks(fileShardBeforeMidnight).size());
    assertTrue(blockDirectory.findBlocks(fileShardAfterMidnight).isEmpty());
    assertEquals(List.of("before midnight", "after midnight"), messages(io, "trace-a"));
    assertEquals(
        List.of(fileShardBeforeMidnight, fileShardAfterMidnight),
        io.findFileShardsOfTraces(List.of("trace-a")).get("trace-a"));
    assertEquals(List.of(TODAY, nextDay), io.findFileShardDates());
  }

  @Test
  void fileShardIndexesContinueAfterRestart() throws IOException {
    // GIVEN: the date folder already holds two shard files
    Path firstIndexFolder = tempDir.resolve("2026-12-29/00");
    Path secondIndexFolder = tempDir.resolve("2026-12-29/01");
    Files.createDirectories(firstIndexFolder);
    Files.createDirectories(secondIndexFolder);
    Files.createFile(firstIndexFolder.resolve("00.log"));
    Files.createFile(secondIndexFolder.resolve("01.log"));

    // WHEN: a service is started on that folder and persists a line
    LogLinesIoServiceShardFilesImpl io = newService();
    persist(io, "trace-a", "first");
    FileShard fileShard = newestFileShard(io, TODAY);

    // THEN: it opens the next index instead of overwriting a file
    assertEquals(TODAY, fileShard.getDate());
    assertEquals(2, fileShard.getIndex());
    assertEquals(
        List.of(fileShard(2026, 12, 29, 0), fileShard(2026, 12, 29, 1), fileShard),
        io.findFileShards(TODAY));
  }

  @Test
  void filesWhichAreNotShardFilesAreIgnored() throws IOException {
    // GIVEN: files of other kinds next to a shard file: a trace file of another tool, a shard file
    // without its leading zero, a shard file in the folder of another index, a shard file directly
    // in the date folder, and a date folder of another kind
    Files.createDirectories(tempDir.resolve("2026-12-29/ab"));
    Files.createFile(tempDir.resolve("2026-12-29/ab/abctrace"));
    Files.createDirectories(tempDir.resolve("2026-12-29/05"));
    Files.createFile(tempDir.resolve("2026-12-29/05/5.log"));
    Files.createDirectories(tempDir.resolve("2026-12-29/06"));
    Files.createFile(tempDir.resolve("2026-12-29/06/07.log"));
    Files.createFile(tempDir.resolve("2026-12-29/08.log"));
    Files.createDirectories(tempDir.resolve("not-a-date"));
    Files.createFile(tempDir.resolve("not-a-date/5.log"));
    LogLinesIoServiceShardFilesImpl io = newService();
    persist(io, "trace-a", "first");
    FileShard fileShard = newestFileShard(io, TODAY);

    // WHEN / THEN: only the shard files are found, in the order in which they were created
    assertEquals(0, fileShard.getIndex());
    assertEquals(List.of(fileShard), io.findFileShards(TODAY));
    assertEquals(List.of(TODAY), io.findFileShardDates());
  }

  @Test
  void fileShardWithoutFileYieldsNothing() {
    // GIVEN: a directory row which names a shard whose file is gone
    LogLinesIoServiceShardFilesImpl io = newService();
    FileShard fileShard = fileShard(2026, 12, 1, 5);
    blockDirectory.addBlock(fileShard, 0, 10, List.of("trace-a"));

    // WHEN / THEN
    assertEquals(List.of(), messages(io, "trace-a"));
    List<String> lines = new ArrayList<>();
    io.pumpFileShardJson(fileShard, line -> lines.add(line) && true);
    assertEquals(List.of(), lines);
    assertEquals(List.of(), io.findFileShards(LocalDate.of(2026, 12, 1)));
  }

  @Test
  void findFileShardsOfTracesListsTheWrittenShardsAndTheOpenOne() {
    // GIVEN: a trace with lines in several written shards, a trace whose lines are all pending,
    // and a trace without lines; all share one processing shard
    LogLinesIoServiceShardFilesImpl io = newService(BLOCK_RAW_SIZE, LONG_PENDING_AGE, 1);
    persist(io, "trace-a", 40);
    persist(io, "trace-b", "pending");
    FileShard openFileShard = newestFileShard(io, TODAY);

    // WHEN / THEN: the first trace is found in its written shards, in order and each once, and in
    // the open shard last; the other two are found in the open shard of the processing shard,
    // which holds the pending lines; an empty collection yields an empty map
    List<FileShard> fileShardsOfA = io.findFileShardsOfTraces(List.of("trace-a")).get("trace-a");
    assertTrue(fileShardsOfA.size() >= 3, fileShardsOfA.toString());
    assertEquals(openFileShard, fileShardsOfA.get(fileShardsOfA.size() - 1));
    for (int i = 1; i < fileShardsOfA.size(); i++) {
      assertTrue(
          fileShardsOfA.get(i - 1).getIndex() < fileShardsOfA.get(i).getIndex(),
          fileShardsOfA.toString());
    }
    Map<String, List<FileShard>> fileShards =
        io.findFileShardsOfTraces(List.of("trace-a", "trace-b", "trace-c"));
    assertEquals(fileShardsOfA, fileShards.get("trace-a"));
    assertEquals(List.of(openFileShard), fileShards.get("trace-b"));
    assertEquals(List.of(openFileShard), fileShards.get("trace-c"));
    assertEquals(Map.of(), io.findFileShardsOfTraces(List.of()));
  }

  @Test
  void damagedBlockDoesNotStopTheLinesOfTheLaterBlocks() throws IOException {
    // GIVEN: two written blocks and the lines of the second one
    LogLinesIoServiceShardFilesImpl io = newService();
    persist(io, "trace-a", 40);
    FileShard fileShard = newestFileShard(io, TODAY);
    List<FileShardBlockRow> blocks = blockDirectory.findBlocks(fileShard);
    assertTrue(blocks.size() >= 2);
    List<String> allMessages = messages(io, "trace-a");
    FileShardBlockRow damagedBlock = blocks.get(1);
    List<String> damagedMessages = messagesOfBlock(shardFile(fileShard), damagedBlock);
    int firstDamagedIndex = allMessages.indexOf(damagedMessages.get(0));

    // WHEN: the bytes of the second block are destroyed
    try (FileChannel channel = FileChannel.open(shardFile(fileShard), StandardOpenOption.WRITE)) {
      FileShardBlockIo.writeBlock(
          channel, damagedBlock.getBlockOffset(), new byte[damagedBlock.getCompressedSize()]);
    }

    // THEN: the lines of the other blocks and the pending ones are read, the damaged ones are
    // skipped
    List<String> expectedMessages = new ArrayList<>(allMessages);
    expectedMessages.subList(firstDamagedIndex, firstDamagedIndex + damagedMessages.size()).clear();
    assertEquals(expectedMessages, messages(io, "trace-a"));
  }

  @Test
  void consumerCanStopTheTraversal() {
    // GIVEN
    LogLinesIoServiceShardFilesImpl io = newService();
    persist(io, "trace-a", 3);

    // WHEN: the consumer stops after the first event
    List<String> messages = new ArrayList<>();
    io.pump("trace-a", event -> messages.add(event.getMessage()) && false);

    // THEN
    assertEquals(List.of("message 0"), messages);
  }

  @Test
  void exceptionOfTheConsumerEndsTheTraversal() {
    // GIVEN
    LogLinesIoServiceShardFilesImpl io = newService();
    persist(io, "trace-a", 3);

    // WHEN: the consumer throws on the first line
    List<String> lines = new ArrayList<>();
    io.pumpJson(
        "trace-a",
        line -> {
          lines.add(line);
          throw new IllegalArgumentException("consumer stopped");
        });

    // THEN: the traversal ended at the exception, which did not reach the caller
    assertEquals(1, lines.size());
  }

  @Test
  void lineOfAnotherTraceWhichMentionsTheTraceIdIsNotOffered() {
    // GIVEN: a line of another trace whose message spells the trace id of the trace read
    LogLinesIoServiceShardFilesImpl io = newService();
    persist(io, "trace-a", "of trace a");
    persist(io, "trace-b", "says \"traceId\":\"trace-a\" inside its message");

    // WHEN / THEN: only the lines of the trace read are offered
    assertEquals(List.of("of trace a"), messages(io, "trace-a"));
  }

  @Test
  void pumpFileShardJsonOffersEveryLineOfTheShardIncludingThePendingOnes() {
    // GIVEN: written blocks and a pending block, with the lines of three traces
    LogLinesIoServiceShardFilesImpl io = newService();
    persist(io, "trace-a", 30);
    persist(io, "trace-b", 10);
    persist(io, "trace-c", "pending");
    FileShard fileShard = newestFileShard(io, TODAY);

    // WHEN
    List<String> lines = new ArrayList<>();
    io.pumpFileShardJson(fileShard, line -> lines.add(line) && true);

    // THEN: every line is offered exactly once
    assertEquals(41, lines.size());
    assertEquals("pending", gson.fromJson(lines.get(40), LogEventData.class).getMessage());

    // AND: the consumer can stop the traversal
    List<String> firstLines = new ArrayList<>();
    io.pumpFileShardJson(fileShard, line -> firstLines.add(line) && firstLines.size() < 3);
    assertEquals(3, firstLines.size());
  }

  @Test
  void openFileShardIsNotDeleted() {
    // GIVEN
    LogLinesIoServiceShardFilesImpl io = newService();
    persist(io, "trace-a", 1);
    FileShard fileShard = newestFileShard(io, TODAY);

    // WHEN / THEN
    assertTrue(io.isFileShardOpen(fileShard));
    assertThrows(IllegalStateException.class, () -> io.deleteFileShard(fileShard));
  }

  @Test
  void closedFileShardIsDeletedWithItsEmptyFoldersAndItsSizeReturned() throws IOException {
    // GIVEN: a shard file which is not open, the only one of its date
    FileShard fileShard = fileShard(2026, 12, 1, 7);
    Files.createDirectories(shardFile(fileShard).getParent());
    Files.write(shardFile(fileShard), new byte[123]);
    LogLinesIoServiceShardFilesImpl io = newService();

    // WHEN
    long deletedSize = io.deleteFileShard(fileShard);

    // THEN: the file is gone with the folders which held nothing else
    assertEquals(123, deletedSize);
    assertFalse(Files.exists(shardFile(fileShard)));
    assertFalse(Files.exists(tempDir.resolve("2026-12-01")));
    assertEquals(0, io.deleteFileShard(fileShard));
  }

  @Test
  void foldersOfADeletedFileShardStayWhileTheyHoldAnotherOne() throws IOException {
    // GIVEN: two shard files of one date, next to each other
    FileShard firstFileShard = fileShard(2026, 12, 1, 120);
    FileShard secondFileShard = fileShard(2026, 12, 1, 121);
    for (FileShard fileShard : List.of(firstFileShard, secondFileShard)) {
      Files.createDirectories(shardFile(fileShard).getParent());
      Files.write(shardFile(fileShard), new byte[10]);
    }
    LogLinesIoServiceShardFilesImpl io = newService();

    // WHEN
    io.deleteFileShard(firstFileShard);

    // THEN: the folders stay as long as they hold the other shard
    assertFalse(Files.exists(shardFile(firstFileShard)));
    assertTrue(Files.exists(shardFile(secondFileShard)));
    io.deleteFileShard(secondFileShard);
    assertFalse(Files.exists(tempDir.resolve("2026-12-01")));
  }

  @Test
  void closeWritesThePendingBlocks() {
    // GIVEN
    LogLinesIoServiceShardFilesImpl io = newService();
    persist(io, "trace-a", 3);
    FileShard fileShard = newestFileShard(io, TODAY);

    // WHEN
    io.close();

    // THEN
    assertEquals(1, blockDirectory.findBlocks(fileShard).size());
    assertFalse(io.isFileShardOpen(fileShard));
  }

  @Test
  void deleteAllRemovesEveryFileAndTheNextLineGoesToANewFileShard() {
    // GIVEN
    LogLinesIoServiceShardFilesImpl io = newService();
    persist(io, "trace-a", 40);
    assertEquals(1, io.findFileShards(TODAY).size());

    // WHEN
    io.deleteAll();

    // THEN: nothing is left, and writing continues in a new file shard
    assertEquals(List.of(), io.findFileShardDates());
    persist(io, "trace-b", "after deleteAll");
    FileShard newFileShard = newestFileShard(io, TODAY);
    assertEquals(0, newFileShard.getIndex());
    assertTrue(Files.exists(shardFile(newFileShard)));
    assertEquals(List.of("after deleteAll"), messages(io, "trace-b"));
  }

  private LogLinesIoServiceShardFilesImpl newService() {
    return newService(BLOCK_RAW_SIZE, LONG_PENDING_AGE, LARGE_FILE_SHARD_MAX_SIZE);
  }

  private LogLinesIoServiceShardFilesImpl newService(
      int blockRawSize, Duration blockMaxPendingAge, long fileShardMaxSize) {
    LogLinesIoServiceShardFilesImpl ret =
        new LogLinesIoServiceShardFilesImpl(
            tempDir.toString(),
            1,
            fileShardMaxSize,
            blockRawSize,
            blockMaxPendingAge,
            POLLING_PERIOD,
            clock,
            blockDirectory,
            persistedBlockSizes::add);
    services.add(ret);
    return ret;
  }

  /** Persists {@code count} lines of the trace. */
  private static void persist(LogLinesIoServiceShardFilesImpl io, String traceId, int count) {
    for (int i = 0; i < count; i++) {
      persist(io, traceId, "message " + i);
    }
  }

  /** Persists one line of the trace the way the persister does. */
  private static void persist(LogLinesIoServiceShardFilesImpl io, String traceId, String message) {
    io.persistLogEvent(event(traceId, traceId + "-span", message));
  }

  private static List<String> messages(LogLinesIoServiceShardFilesImpl io, String traceId) {
    List<String> ret = new ArrayList<>();
    io.pump(traceId, event -> ret.add(event.getMessage()) && true);
    return ret;
  }

  /** Returns the messages of the lines stored in the block, reading the block from the file. */
  private static List<String> messagesOfBlock(Path fileShardFile, FileShardBlockRow block)
      throws IOException {
    List<String> ret = new ArrayList<>();
    FileShardBlockIo.pumpBlockLines(
        fileShardFile,
        block.getBlockOffset(),
        block.getCompressedSize(),
        line -> ret.add(gson.fromJson(line, LogEventData.class).getMessage()) && true);
    return ret;
  }

  private static long sizeOf(Path file) {
    try {
      return Files.size(file);
    } catch (IOException e) {
      throw new IllegalStateException("Cannot read the size of " + file, e);
    }
  }

  private Path shardFile(FileShard fileShard) {
    return FileShardTestSupport.shardFile(tempDir, fileShard);
  }

  /**
   * Returns the file shard which the service writes to at the moment: the one with the highest
   * index of the date.
   */
  private static FileShard newestFileShard(LogLinesIoServiceShardFilesImpl io, LocalDate date) {
    List<FileShard> fileShards = io.findFileShards(date);
    return fileShards.get(fileShards.size() - 1);
  }

  private static LogEventData event(String traceId, String spanId, String message) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(traceId);
    ret.setSpanId(spanId);
    ret.setServiceName("svc");
    ret.setServiceVersion("1");
    ret.setMessage(message);
    return ret;
  }

  private static FileShard fileShard(int year, int month, int day, int index) {
    FileShard ret = new FileShard();
    ret.setDate(LocalDate.of(year, month, day));
    ret.setIndex(index);
    return ret;
  }

  private static void await(BooleanSupplier condition, String failureMessage)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + 5_000;
    while (!condition.getAsBoolean()) {
      if (System.currentTimeMillis() > deadline) {
        throw new AssertionError(failureMessage);
      }
      Thread.sleep(20);
    }
  }

  /** A clock whose current instant the test sets. */
  private static final class MutableClock extends Clock {
    private Instant instant;

    private MutableClock(Instant instant) {
      this.instant = instant;
    }

    private void set(Instant instant) {
      this.instant = instant;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return instant;
    }
  }
}
