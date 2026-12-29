package org.dlog.webapp.logs_persister.impl;

import com.google.common.base.Preconditions;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Stream;
import org.apache.commons.io.FileUtils;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.db.rows.FileShardBlockRow;
import org.dlog.webapp.logs_persister.FileShard;
import org.dlog.webapp.logs_persister.FileShardBlockDirectory;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.PersistThreads;
import org.dlog.webapp.logs_persister.PersistedBytesCounter;
import org.dlog.webapp.utils.IdleTrigger;
import org.dlog.webapp.utils.StorageSize;
import org.dlog.webapp.utils.TraceIdShards;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Stores the lines of log events in file shards under {@code logdata.storage.base-path} the way
 * {@link LogLinesIoService} describes.
 *
 * <p>State is sharded by trace id: every line of a trace is appended by the processing shard of the
 * trace under its own lock, so different processing shards write in parallel, and the events of one
 * trace keep their order. The block directory is the {@code file_shard_blocks} table.
 */
public class LogLinesIoServiceShardFilesImpl implements LogLinesIoService {
  private static final String FILE_SHARD_FILE_SUFFIX = ".log";

  /** Holds how many digits of the index of a file shard name the folder the file lies in. */
  private static final int FILE_SHARD_INDEX_FOLDER_DIGITS = 2;

  /** Holds the JSON which every stored line starts its trace id with. */
  private static final String TRACE_ID_JSON_PREFIX = "\"traceId\":";

  /** Holds how often a processing shard checks whether its pending block has to be written. */
  private static final Duration BLOCK_FLUSH_POLLING_PERIOD = Duration.ofSeconds(1);

  private final Logger log = LoggerFactory.getLogger(getClass());

  private final Gson gson = new GsonBuilder().create();
  private final String basePath;
  private final int processingShardsCount;
  private final long fileShardMaxSizeBytes;
  private final int blockRawSizeBytes;
  private final Duration blockMaxPendingAge;
  private final Duration blockFlushPollingPeriod;
  private final FileShardBlockDirectory fileShardBlockDirectory;
  private final PersistedBytesCounter persistedBytesCounter;
  private final Clock clock;

  private final FileShardIndexes fileShardIndexes = new FileShardIndexes();
  private final ProcessingShard[] processingShards;

  /**
   * Creates the service with the given storage folder and settings.
   *
   * @param processingShardsCount the number of processing shards, {@code logs-persist.shards}
   * @param fileShardMaxSizeBytes the size at which a file shard is closed, {@code
   *     logdata.storage.shard-max-size}
   * @param blockRawSizeBytes the size of uncompressed lines which makes a block, {@code
   *     logdata.storage.block-raw-size}
   * @param blockMaxPendingAge the maximum age of the oldest line of a pending block, {@code
   *     logdata.storage.block-max-pending-age-seconds}
   * @param persistedBytesCounter receives the size of every block written; it must be cheap and
   *     non-blocking because it is invoked while holding the lock of a processing shard
   */
  public LogLinesIoServiceShardFilesImpl(
      String basePath,
      int processingShardsCount,
      long fileShardMaxSizeBytes,
      int blockRawSizeBytes,
      Duration blockMaxPendingAge,
      FileShardBlockDirectory fileShardBlockDirectory,
      PersistedBytesCounter persistedBytesCounter) {
    this(
        basePath,
        processingShardsCount,
        fileShardMaxSizeBytes,
        blockRawSizeBytes,
        blockMaxPendingAge,
        BLOCK_FLUSH_POLLING_PERIOD,
        Clock.systemUTC(),
        fileShardBlockDirectory,
        persistedBytesCounter);
  }

  /**
   * Creates the service with the given storage folder, settings and clock.
   *
   * @param blockFlushPollingPeriod how often a processing shard checks whether its pending block
   *     has to be written because no line arrived
   * @param clock provides the current date, in UTC
   */
  LogLinesIoServiceShardFilesImpl(
      String basePath,
      int processingShardsCount,
      long fileShardMaxSizeBytes,
      int blockRawSizeBytes,
      Duration blockMaxPendingAge,
      Duration blockFlushPollingPeriod,
      Clock clock,
      FileShardBlockDirectory fileShardBlockDirectory,
      PersistedBytesCounter persistedBytesCounter) {
    Preconditions.checkArgument(
        processingShardsCount >= 1, "processingShardsCount must be >= 1: " + processingShardsCount);
    Preconditions.checkArgument(
        fileShardMaxSizeBytes > 0, "fileShardMaxSizeBytes must be > 0: " + fileShardMaxSizeBytes);
    Preconditions.checkArgument(
        blockRawSizeBytes > 0, "blockRawSizeBytes must be > 0: " + blockRawSizeBytes);
    Preconditions.checkNotNull(blockMaxPendingAge, "blockMaxPendingAge must not be null");
    Preconditions.checkArgument(
        blockMaxPendingAge.toMillis() > 0, "blockMaxPendingAge must be > 0: " + blockMaxPendingAge);
    Preconditions.checkNotNull(blockFlushPollingPeriod, "blockFlushPollingPeriod must not be null");
    Preconditions.checkNotNull(clock, "clock must not be null");
    Preconditions.checkNotNull(fileShardBlockDirectory, "fileShardBlockDirectory must not be null");
    Preconditions.checkNotNull(persistedBytesCounter, "persistedBytesCounter must not be null");
    this.basePath = basePath;
    this.processingShardsCount = processingShardsCount;
    this.fileShardMaxSizeBytes = fileShardMaxSizeBytes;
    this.blockRawSizeBytes = blockRawSizeBytes;
    this.blockMaxPendingAge = blockMaxPendingAge;
    this.blockFlushPollingPeriod = blockFlushPollingPeriod;
    this.clock = clock;
    this.fileShardBlockDirectory = fileShardBlockDirectory;
    this.persistedBytesCounter = persistedBytesCounter;
    ensureBasePathReady(basePath);

    this.processingShards = new ProcessingShard[processingShardsCount];
    for (int i = 0; i < processingShardsCount; i++) {
      this.processingShards[i] = new ProcessingShard(i);
    }
  }

  /** Creates the base path when it does not exist and checks that files can be written to it. */
  private static void ensureBasePathReady(String basePath) {
    Preconditions.checkArgument(basePath != null && !basePath.isBlank(), "basePath is required");
    try {
      Files.createDirectories(Path.of(basePath));
      File probeFile = new File(basePath, "test" + System.currentTimeMillis());
      FileUtils.write(probeFile, "test", StandardCharsets.UTF_8);
      Preconditions.checkState(
          probeFile.delete(), "Failed to delete file: %s", probeFile.getAbsolutePath());
    } catch (Exception e) {
      throw new RuntimeException("Failed to ensure base path for logs: " + basePath, e);
    }
  }

  @Override
  public void persistLogEvent(LogEventData event) {
    processingShardOf(event.getTraceId()).appendLines(List.of(event));
  }

  @Override
  public void persistLogEvents(Collection<LogEventData> events) {
    if (events == null || events.isEmpty()) {
      return;
    }

    // Group events by processing shard so each lock is acquired at most once per batch. Events of
    // one processing shard keep their relative order, which preserves per-trace line ordering
    // within the batch.
    Map<Integer, List<LogEventData>> eventsByShard = new HashMap<>();
    for (LogEventData event : events) {
      eventsByShard
          .computeIfAbsent(
              TraceIdShards.shardFor(event.getTraceId(), processingShardsCount),
              shardIndex -> new ArrayList<>())
          .add(event);
    }
    for (Map.Entry<Integer, List<LogEventData>> shardBatch : eventsByShard.entrySet()) {
      processingShards[shardBatch.getKey()].appendLines(shardBatch.getValue());
    }
  }

  @Override
  public long deleteFileShard(FileShard fileShard) {
    Preconditions.checkNotNull(fileShard, "fileShard must not be null");
    Preconditions.checkState(
        !isFileShardOpen(fileShard), "fileShard must not be open for writing: %s", fileShard);
    Path file = fileShardFile(fileShard);
    long fileSize = StorageSize.sizeBytes(file);
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      throw new RuntimeException("Failed to delete file shard " + file, e);
    }
    deleteFolderIfEmpty(file.getParent());
    deleteFolderIfEmpty(file.getParent().getParent());
    return fileSize;
  }

  /** Deletes the folder when nothing is left in it, which a writer may have put there meanwhile. */
  private void deleteFolderIfEmpty(Path folder) {
    try (DirectoryStream<Path> children = Files.newDirectoryStream(folder)) {
      if (children.iterator().hasNext()) {
        return;
      }
      Files.deleteIfExists(folder);
    } catch (DirectoryNotEmptyException e) {
      log.debug("Folder {} received a file in the meantime and is kept", folder);
    } catch (IOException e) {
      log.warn("Failed to remove the empty folder {}", folder, e);
    }
  }

  @Override
  public boolean isFileShardOpen(FileShard fileShard) {
    Preconditions.checkNotNull(fileShard, "fileShard must not be null");
    for (ProcessingShard shard : processingShards) {
      if (shard.isOpenFileShard(fileShard)) {
        return true;
      }
    }
    return false;
  }

  @Override
  public List<LocalDate> findFileShardDates() {
    Path baseDirectory = Path.of(basePath);
    if (!Files.isDirectory(baseDirectory)) {
      return List.of();
    }
    List<LocalDate> ret = new ArrayList<>();
    try (Stream<Path> entries = Files.list(baseDirectory)) {
      for (Path entry : entries.filter(Files::isDirectory).toList()) {
        LocalDate date = dateOf(entry.getFileName().toString());
        if (date != null) {
          ret.add(date);
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to list the date folders in " + baseDirectory, e);
    }
    Collections.sort(ret);
    return ret;
  }

  @Override
  public List<FileShard> findFileShards(LocalDate date) {
    Preconditions.checkNotNull(date, "date must not be null");
    Path dateDirectory = Path.of(basePath, date.toString());
    if (!Files.isDirectory(dateDirectory)) {
      return List.of();
    }
    List<FileShard> ret = new ArrayList<>();
    try (Stream<Path> indexFolders = Files.list(dateDirectory)) {
      for (Path indexFolder : indexFolders.filter(Files::isDirectory).toList()) {
        addIndexFolderFileShards(date, indexFolder, ret);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to list the file shards in " + dateDirectory, e);
    }
    ret.sort(Comparator.comparingInt(FileShard::getIndex));
    return ret;
  }

  private static void addIndexFolderFileShards(
      LocalDate date, Path indexFolder, List<FileShard> fileShards) throws IOException {
    String folderName = indexFolder.getFileName().toString();
    try (DirectoryStream<Path> files = Files.newDirectoryStream(indexFolder)) {
      for (Path file : files) {
        FileShard fileShard = fileShardOf(date, folderName, file.getFileName().toString());
        if (fileShard != null) {
          fileShards.add(fileShard);
        }
      }
    }
  }

  /**
   * Returns the date which the name of a date folder spells, or {@code null} for any other name.
   */
  private static LocalDate dateOf(String folderName) {
    try {
      return LocalDate.parse(folderName);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  /**
   * Returns the file shard which the file of the index folder names, or {@code null} when the file
   * is not the file of a file shard.
   */
  private static FileShard fileShardOf(LocalDate date, String folderName, String fileName) {
    if (!fileName.endsWith(FILE_SHARD_FILE_SUFFIX)) {
      return null;
    }
    String indexDigits = fileName.substring(0, fileName.length() - FILE_SHARD_FILE_SUFFIX.length());
    int index;
    try {
      index = Integer.parseInt(indexDigits);
    } catch (NumberFormatException e) {
      return null;
    }
    boolean namesFileShard =
        index >= 0
            && indexDigits.equals(paddedFileShardIndex(index))
            && folderName.length() == FILE_SHARD_INDEX_FOLDER_DIGITS
            && indexDigits.startsWith(folderName);
    return namesFileShard ? newFileShard(date, index) : null;
  }

  /**
   * Returns the index of a file shard as its file spells it: with a leading zero when it has a
   * single digit.
   */
  private static String paddedFileShardIndex(int index) {
    return index < 10 ? "0" + index : Integer.toString(index);
  }

  @Override
  public void pump(String traceId, Function<LogEventData, Boolean> consumer) {
    pumpLinesOfTrace(
        traceId,
        new TraceLinesTraversal(
            null, Preconditions.checkNotNull(consumer, "consumer must not be null")));
  }

  @Override
  public void pumpJson(String traceId, Function<String, Boolean> consumer) {
    pumpLinesOfTrace(
        traceId,
        new TraceLinesTraversal(
            Preconditions.checkNotNull(consumer, "consumer must not be null"), null));
  }

  @Override
  public Map<String, List<FileShard>> findFileShardsOfTraces(Collection<String> traceIds) {
    Preconditions.checkNotNull(traceIds, "traceIds must not be null");
    Map<String, List<FileShard>> ret = new HashMap<>();
    for (FileShardBlockRow block : fileShardBlockDirectory.findBlocksOfTraces(traceIds)) {
      addFileShard(ret, block.getTraceId(), fileShardOf(block));
    }
    // The lines which are still pending lie in the open file shard of the processing shard of the
    // trace, which the block directory does not know yet
    for (String traceId : traceIds) {
      FileShard openFileShard = processingShardOf(traceId).findOpenFileShard();
      if (openFileShard != null) {
        addFileShard(ret, traceId, openFileShard);
      }
    }
    return ret;
  }

  /** Adds the file shard to the shards of the trace unless it is among them already. */
  private static void addFileShard(
      Map<String, List<FileShard>> fileShardsByTraceId, String traceId, FileShard fileShard) {
    List<FileShard> fileShards =
        fileShardsByTraceId.computeIfAbsent(traceId, traceIdOfTrace -> new ArrayList<>());
    if (!fileShards.contains(fileShard)) {
      fileShards.add(fileShard);
    }
  }

  @Override
  public void pumpFileShardJson(FileShard fileShard, Function<String, Boolean> consumer) {
    Preconditions.checkNotNull(fileShard, "fileShard must not be null");
    Preconditions.checkNotNull(consumer, "consumer must not be null");
    // The pending block is copied before the directory is read: a block written in between is then
    // scanned twice, which a search for a text tolerates, rather than not at all
    byte[] pendingBlock = copyPendingBlockIfOpen(fileShard);
    Function<String, Boolean> guardedConsumer = stoppingAtException(consumer);
    if (!pumpStoredFileShardLines(fileShard, guardedConsumer)) {
      return;
    }
    if (pendingBlock != null) {
      FileShardBlockIo.pumpRawLines(pendingBlock, guardedConsumer);
    }
  }

  @Override
  public void deleteAll() {
    for (ProcessingShard shard : processingShards) {
      synchronized (shard.syncRoot) {
        shard.discardOpenFileShard();
      }
    }
    fileShardIndexes.reset();
    try {
      FileUtils.cleanDirectory(new File(basePath));
    } catch (IOException e) {
      log.warn("deleteAll failed within {}", basePath, e);
    }
  }

  @Override
  public void close() {
    for (ProcessingShard shard : processingShards) {
      synchronized (shard.syncRoot) {
        shard.finishOpenFileShard();
      }
    }
  }

  private ProcessingShard processingShardOf(String traceId) {
    return processingShards[TraceIdShards.shardFor(traceId, processingShardsCount)];
  }

  private Path fileShardFile(FileShard fileShard) {
    String index = paddedFileShardIndex(fileShard.getIndex());
    return Path.of(
        basePath,
        fileShard.getDate().toString(),
        index.substring(0, FILE_SHARD_INDEX_FOLDER_DIGITS),
        index + FILE_SHARD_FILE_SUFFIX);
  }

  /**
   * Pumps the lines of the trace from the blocks which hold them, in the order of the file shards
   * and of the blocks in their files, then the lines which are still pending.
   */
  private void pumpLinesOfTrace(String traceId, TraceLinesTraversal traversal) {
    Preconditions.checkNotNull(traceId, "traceId must not be null");
    String traceIdAsJson = gson.toJson(traceId);
    Map<FileShard, List<FileShardBlockRow>> blocksByFileShard = new LinkedHashMap<>();
    for (FileShardBlockRow block : fileShardBlockDirectory.findBlocksOfTraces(List.of(traceId))) {
      blocksByFileShard
          .computeIfAbsent(fileShardOf(block), fileShard -> new ArrayList<>())
          .add(block);
    }
    for (Map.Entry<FileShard, List<FileShardBlockRow>> entry : blocksByFileShard.entrySet()) {
      pumpBlocksLinesOfTrace(traceId, traceIdAsJson, entry.getKey(), entry.getValue(), traversal);
      if (!traversal.goesOn()) {
        return;
      }
    }
    pumpPendingLines(traceId, traceIdAsJson, traversal);
  }

  /**
   * Pumps the lines of the trace stored in the blocks of the file shard, reading only those blocks.
   */
  private void pumpBlocksLinesOfTrace(
      String traceId,
      String traceIdAsJson,
      FileShard fileShard,
      List<FileShardBlockRow> blocks,
      TraceLinesTraversal traversal) {
    Path file = fileShardFile(fileShard);
    if (!Files.isRegularFile(file)) {
      log.debug("File shard {} is gone, its lines of trace {} are skipped", file, traceId);
      return;
    }
    for (FileShardBlockRow block : blocks) {
      boolean goesOn =
          FileShardBlockIo.pumpBlockLines(
              file,
              block.getBlockOffset(),
              block.getCompressedSize(),
              line -> offerLineIfOfTrace(line, traceId, traceIdAsJson, traversal));
      if (!goesOn) {
        return;
      }
    }
  }

  /** Pumps the lines of the trace which are still in the pending block of its processing shard. */
  private void pumpPendingLines(
      String traceId, String traceIdAsJson, TraceLinesTraversal traversal) {
    byte[] pendingBlock = processingShardOf(traceId).copyPendingBlock();
    FileShardBlockIo.pumpRawLines(
        pendingBlock, line -> offerLineIfOfTrace(line, traceId, traceIdAsJson, traversal));
  }

  /**
   * Deserializes the line and offers it to the traversal when it belongs to the trace. A line of
   * another trace is told apart by the trace id in its JSON, without being deserialized. A line
   * which cannot be deserialized ends the block it is part of.
   */
  private boolean offerLineIfOfTrace(
      String line, String traceId, String traceIdAsJson, TraceLinesTraversal traversal) {
    if (!line.contains(TRACE_ID_JSON_PREFIX + traceIdAsJson)) {
      return true;
    }
    LogEventData event;
    try {
      event = gson.fromJson(line, LogEventData.class);
    } catch (Exception e) {
      log.debug("Failed to deserialize line\n{}", line, e);
      return false;
    }
    if (event == null || !traceId.equals(event.getTraceId())) {
      return true;
    }
    return traversal.offerStoredLine(line, event);
  }

  /**
   * Pumps every stored line of the file shard, without telling the traces apart.
   *
   * @return {@code false} when the consumer ended the traversal
   */
  private boolean pumpStoredFileShardLines(
      FileShard fileShard, Function<String, Boolean> lineConsumer) {
    Path file = fileShardFile(fileShard);
    if (!Files.isRegularFile(file)) {
      log.debug("File shard {} is gone, its lines are skipped", file);
      return true;
    }
    for (FileShardBlockRow block : fileShardBlockDirectory.findBlocks(fileShard)) {
      boolean goesOn =
          FileShardBlockIo.pumpBlockLines(
              file, block.getBlockOffset(), block.getCompressedSize(), lineConsumer);
      if (!goesOn) {
        return false;
      }
    }
    return true;
  }

  /** Returns a consumer which stops the traversal at an exception of the given consumer. */
  private Function<String, Boolean> stoppingAtException(Function<String, Boolean> consumer) {
    return line -> {
      try {
        return consumer.apply(line);
      } catch (Exception e) {
        log.warn("Consumer threw exception", e);
        return false;
      }
    };
  }

  /** Returns a copy of the pending block of the processing shard which writes the file shard. */
  private byte[] copyPendingBlockIfOpen(FileShard fileShard) {
    for (ProcessingShard shard : processingShards) {
      byte[] pendingBlock = shard.copyPendingBlockIfOpen(fileShard);
      if (pendingBlock != null) {
        return pendingBlock;
      }
    }
    return null;
  }

  private static FileShard newFileShard(LocalDate date, int index) {
    FileShard ret = new FileShard();
    ret.setDate(date);
    ret.setIndex(index);
    return ret;
  }

  /** Returns the file shard in which the block of the directory row lies. */
  private static FileShard fileShardOf(FileShardBlockRow block) {
    return newFileShard(block.getFileShardDate(), block.getFileShardIndex());
  }

  /**
   * Receives the lines of one trace and remembers when the consumer ended the traversal. The
   * consumer receives either the raw lines or the deserialized events, whichever is not {@code
   * null}.
   */
  private final class TraceLinesTraversal {
    private final Function<String, Boolean> rawLineConsumer;
    private final Function<LogEventData, Boolean> eventConsumer;
    private boolean stopped;

    private TraceLinesTraversal(
        Function<String, Boolean> rawLineConsumer, Function<LogEventData, Boolean> eventConsumer) {
      this.rawLineConsumer = rawLineConsumer;
      this.eventConsumer = eventConsumer;
    }

    /** Tells whether the consumer has not ended the traversal yet. */
    private boolean goesOn() {
      return !stopped;
    }

    /** Offers a line stored in a file shard together with the event deserialized from it. */
    private boolean offerStoredLine(String line, LogEventData event) {
      return offer(
          () -> rawLineConsumer != null ? rawLineConsumer.apply(line) : eventConsumer.apply(event));
    }

    /** Ends the traversal at an exception of the consumer instead of failing the caller. */
    private boolean offer(BooleanSupplier lineOffer) {
      try {
        stopped = !lineOffer.getAsBoolean();
      } catch (Exception e) {
        log.warn("Consumer threw exception", e);
        stopped = true;
      }
      return !stopped;
    }
  }

  /**
   * Holds the open file shard and the pending block of one processing shard. The pending block is
   * the uncompressed text of the lines which were appended since the last block was written; it
   * exists for readers through this class until it is written.
   */
  private final class ProcessingShard {
    private final Object syncRoot = new Object();

    /** Writes the pending block when no line arrives for the maximum pending age. */
    private final IdleTrigger blockFlushTrigger;

    private FileChannel openFileShardChannel;
    private FileShard openFileShard;
    private long openFileShardSizeBytes;
    private final ByteArrayOutputStream pendingBlock = new ByteArrayOutputStream();
    private final LinkedHashSet<String> pendingBlockTraceIds = new LinkedHashSet<>();
    private long pendingBlockOldestLineAtMillis;

    private ProcessingShard(int index) {
      blockFlushTrigger =
          new IdleTrigger(
              PersistThreads.NAME_PREFIX + "shard-" + index + "-block",
              this::writePendingBlock,
              syncRoot,
              blockMaxPendingAge,
              blockFlushPollingPeriod);
    }

    private void appendLines(List<LogEventData> events) {
      synchronized (syncRoot) {
        try {
          closeOpenFileShardIfDue();
          for (LogEventData event : events) {
            appendLine(event);
          }
          blockFlushTrigger.postpone();
        } catch (Exception e) {
          throw new RuntimeException("Failed to persist log line", e);
        }
      }
    }

    /**
     * Closes the open file shard when it reached its maximum size or belongs to another date than
     * today, after writing the pending block to it, and opens the next one.
     */
    private void closeOpenFileShardIfDue() {
      LocalDate today = LocalDate.now(clock);
      if (openFileShard == null
          || !openFileShard.getDate().equals(today)
          || openFileShardSizeBytes >= fileShardMaxSizeBytes) {
        writePendingBlock();
        openNextFileShard(today);
      }
    }

    private void appendLine(LogEventData event) {
      byte[] line = (gson.toJson(event) + "\n").getBytes(StandardCharsets.UTF_8);
      boolean startsBlock = pendingBlock.size() == 0;
      if (!startsBlock && pendingBlock.size() + line.length > blockRawSizeBytes) {
        writePendingBlock();
        startsBlock = true;
      }
      pendingBlock.writeBytes(line);
      pendingBlockTraceIds.add(event.getTraceId());
      long now = System.currentTimeMillis();
      if (startsBlock) {
        pendingBlockOldestLineAtMillis = now;
      }
      if (pendingBlock.size() >= blockRawSizeBytes
          || now - pendingBlockOldestLineAtMillis >= blockMaxPendingAge.toMillis()) {
        writePendingBlock();
      }
    }

    /**
     * Appends the pending block to the open file shard and records it in the block directory. The
     * pending block is left as it is when either step fails, so the next attempt writes it again.
     */
    private void writePendingBlock() {
      if (pendingBlock.size() == 0) {
        return;
      }
      try {
        long blockOffset = openFileShardSizeBytes;
        byte[] block = FileShardBlockIo.compress(pendingBlock.toByteArray());
        FileShardBlockIo.writeBlock(openFileShardChannel, blockOffset, block);
        fileShardBlockDirectory.addBlock(
            openFileShard, blockOffset, block.length, pendingBlockTraceIds);
        openFileShardSizeBytes += block.length;
        persistedBytesCounter.addPersistedBytes(block.length);
        pendingBlock.reset();
        pendingBlockTraceIds.clear();
      } catch (Exception e) {
        throw new RuntimeException(
            "Failed to write the pending block to file shard " + openFileShard, e);
      }
    }

    private void openNextFileShard(LocalDate date) {
      closeOpenFileShardChannel();
      int index = fileShardIndexes.nextIndexFor(date);
      Path file = fileShardFile(newFileShard(date, index));
      try {
        Files.createDirectories(file.getParent());
        openFileShardChannel =
            FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
      } catch (IOException e) {
        throw new RuntimeException("Failed to create file shard " + file, e);
      }
      openFileShard = newFileShard(date, index);
      openFileShardSizeBytes = 0;
    }

    /** Tells whether the shard is the one this processing shard writes to at the moment. */
    private boolean isOpenFileShard(FileShard fileShard) {
      synchronized (syncRoot) {
        return fileShard.equals(openFileShard);
      }
    }

    /** Returns the file shard this processing shard writes to at the moment, if there is one. */
    private FileShard findOpenFileShard() {
      synchronized (syncRoot) {
        return openFileShard == null
            ? null
            : newFileShard(openFileShard.getDate(), openFileShard.getIndex());
      }
    }

    /** Returns a copy of the pending block, which is empty when no line is pending. */
    private byte[] copyPendingBlock() {
      synchronized (syncRoot) {
        return pendingBlock.toByteArray();
      }
    }

    /**
     * Returns a copy of the pending block when the shard is the open one, otherwise {@code null}.
     */
    private byte[] copyPendingBlockIfOpen(FileShard fileShard) {
      synchronized (syncRoot) {
        return fileShard.equals(openFileShard) ? pendingBlock.toByteArray() : null;
      }
    }

    /** Writes the pending block to the open file shard, then closes the file. */
    private void finishOpenFileShard() {
      try {
        writePendingBlock();
      } catch (Exception e) {
        log.warn(
            "The pending block of file shard {} was not written before the shutdown",
            openFileShard,
            e);
      }
      discardOpenFileShard();
    }

    /** Closes the open file shard and drops its pending block. */
    private void discardOpenFileShard() {
      closeOpenFileShardChannel();
      openFileShard = null;
      pendingBlock.reset();
      pendingBlockTraceIds.clear();
    }

    private void closeOpenFileShardChannel() {
      if (openFileShardChannel == null) {
        return;
      }
      try {
        openFileShardChannel.close();
      } catch (IOException e) {
        log.warn("Failed to close file shard {}", openFileShard, e);
      }
      openFileShardChannel = null;
    }
  }

  /**
   * Allocates the indexes of the file shards of one date. The indexes of a date start after the
   * highest index which exists in the date folder, so they continue after a restart.
   */
  private final class FileShardIndexes {
    private LocalDate date;
    private int nextIndex;

    /** Returns the index of the next file shard of the date. */
    private synchronized int nextIndexFor(LocalDate date) {
      if (!date.equals(this.date)) {
        this.date = date;
        this.nextIndex = highestExistingIndex(date) + 1;
      }
      return nextIndex++;
    }

    /** Makes the next index of every date start again from the date folder. */
    private synchronized void reset() {
      date = null;
    }

    private int highestExistingIndex(LocalDate date) {
      int ret = -1;
      for (FileShard fileShard : findFileShards(date)) {
        ret = Math.max(ret, fileShard.getIndex());
      }
      return ret;
    }
  }
}
