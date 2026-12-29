package org.dlog.webapp.logs_persister;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.dlog.shared.dto.LogEventData;

/**
 * Stores the lines of log events in file shards and reads them back.
 *
 * <p>A file shard is one file under {@code logdata.storage.base-path} which holds the lines of many
 * traces. Its path is {@code <yyyy-MM-dd>/<xy>/<index>.log}: the UTC date on which it was opened,
 * then a folder named after the first two digits of its index, then the file named after the index
 * with a leading zero when it has a single digit, such as {@code 2026-12-24/05/05.log} for the
 * index 5 and {@code 2026-12-24/12/123.log} for the index 123. Each processing shard ({@code
 * logs-persist.shards}) writes one open file shard at a time, so no two writers touch the same
 * file. The lines of a processing shard accumulate in a pending block in memory. When the block
 * holds {@code logdata.storage.block-raw-size} bytes or its oldest line is older than {@code
 * logdata.storage.block-max-pending-age-seconds}, it is compressed into one gzip member and
 * appended to the open file shard, and the place of the block in the file and the traces which have
 * lines in it are recorded in the {@code file_shard_blocks} table. A file shard is closed when its
 * size reaches {@code logdata.storage.shard-max-size} or when the UTC date changes.
 *
 * <p>The lines of a trace are found through the block directory, which holds one row per trace and
 * block which says where the block is, so only the blocks of the trace are read and decompressed.
 * Lines which are still pending are read from memory, so a line is readable as soon as it is
 * persisted. A file shard which the clean-up deleted in the meantime is skipped.
 */
public interface LogLinesIoService {

  /**
   * Appends the line of the event to the pending block of the processing shard of the trace. The
   * line goes to the open file shard of the processing shard; a file shard is closed when it
   * reached its maximum size or belongs to another date than today, and the pending block is
   * written to it before.
   *
   * @throws RuntimeException when a full pending block cannot be written to its file shard
   */
  void persistLogEvent(LogEventData event);

  /**
   * Appends the lines of the events like {@link #persistLogEvent(LogEventData)} does, acquiring the
   * lock of each processing shard once for all its events of the batch.
   *
   * @throws RuntimeException when a full pending block cannot be written to its file shard
   */
  void persistLogEvents(Collection<LogEventData> events);

  /**
   * Deletes the file of the shard, and the folders of the shard when no file shard is left in them.
   * The block directory of the shard is left to the caller.
   *
   * @return the size of the deleted file in bytes, zero when the file does not exist
   * @throws IllegalStateException when the shard is open for writing
   * @throws RuntimeException when the file cannot be deleted
   */
  long deleteFileShard(FileShard fileShard);

  /** Tells whether the shard is the one a processing shard writes to at the moment. */
  boolean isFileShardOpen(FileShard fileShard);

  /**
   * Finds the dates which have a folder in the storage folder, in ascending order. There is one
   * date per day of storage, so the result is small, and it lets a caller walk through the file
   * shards with {@link #findFileShards(LocalDate)} one date at a time.
   *
   * @throws RuntimeException when the storage folder cannot be read
   */
  List<LocalDate> findFileShardDates();

  /**
   * Finds the file shards of the date whose files exist, ordered by index, which is the order in
   * which they were created. Returns an empty list when the date has no folder.
   *
   * @throws RuntimeException when the folder of the date cannot be read
   */
  List<FileShard> findFileShards(LocalDate date);

  /**
   * Pumps the stored log events of the given trace to the consumer, which returns {@code false} to
   * stop the traversal. The traversal also ends without an exception at an exception of the
   * consumer and at a block which cannot be read up to its end; the consumer has received every
   * event before that point. A trace without stored lines yields no event.
   */
  void pump(String traceId, Function<LogEventData, Boolean> consumer);

  /**
   * Pumps the log contents to the consumer like {@link #pump(String, Function)} does, but the
   * consumer receives each stored line as raw JSON, exactly as persisted, with no deserialization
   * into {@link LogEventData}.
   */
  void pumpJson(String traceId, Function<String, Boolean> consumer);

  /**
   * Finds the file shards which hold lines of each of the given traces: the shards of the blocks
   * which were written for the trace, according to the block directory, and the open file shard of
   * the processing shard of the trace, which holds the lines which are still pending.
   *
   * @param traceIds the traces; an empty collection yields an empty map
   * @return for every trace which has written blocks or whose processing shard has an open file
   *     shard, its file shards with the written ones first; a trace with neither has no entry
   */
  Map<String, List<FileShard>> findFileShardsOfTraces(Collection<String> traceIds);

  /**
   * Pumps every line stored in the file shard to the consumer in the order in which the lines were
   * persisted, including the lines which are still pending. The consumer returns {@code false} to
   * stop the traversal, which also ends at an exception of the consumer and skips a block which
   * cannot be read up to its end. A shard whose file does not exist yields no lines.
   */
  void pumpFileShardJson(FileShard fileShard, Function<String, Boolean> consumer);

  /**
   * Deletes every stored log file and closes the open file shards. The rows of the block directory
   * are left to the caller. A failure to delete the files is logged.
   */
  void deleteAll();

  /**
   * Writes the pending block of every processing shard to its file shard and closes the files, so
   * that a line which was persisted is not lost when the application stops in an orderly way.
   */
  void close();
}
