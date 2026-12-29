package org.dlog.webapp.db.dao;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.dlog.webapp.db.rows.FileShardBlockRow;
import org.summerb.easycrud.EasyCrudService;
import org.summerb.easycrud.scaffold.SqlQuery;

public interface FileShardBlockRowService extends EasyCrudService<Long, FileShardBlockRow> {
  String TERM = "term.fileShardBlock";

  /**
   * Finds the blocks of the file shard, each once, in the order in which they are stored in its
   * file. The rows do not name a trace.
   *
   * @return the blocks, an empty list when the directory holds no block of the shard
   */
  @SqlQuery(
      """
      SELECT DISTINCT file_shard_date, file_shard_index, block_offset, compressed_size
      FROM file_shard_blocks
      WHERE file_shard_date = :fileShardDate AND file_shard_index = :fileShardIndex
      ORDER BY block_offset
      """)
  List<FileShardBlockRow> findBlocksOfFileShard(LocalDate fileShardDate, int fileShardIndex);

  /**
   * Finds the rows which say in which blocks the lines of the traces are stored, in the order of
   * the file shards and of the blocks in their files. A trace which has no stored lines has no row.
   *
   * @param traceIds ids of the traces; must not be empty
   * @return one row per trace and block which holds lines of the trace
   */
  @SqlQuery(
      """
      SELECT file_shard_date, file_shard_index, block_offset, compressed_size, trace_id
      FROM file_shard_blocks
      WHERE trace_id IN (:traceIds)
      ORDER BY file_shard_date, file_shard_index, block_offset
      """)
  List<FileShardBlockRow> findBlocksOfTraces(Collection<String> traceIds);

  /**
   * Finds the traces which have lines stored in the file shard and in no other file shard.
   *
   * @return the ids of the traces, an empty list when every trace of the shard has lines in another
   *     shard too
   */
  @SqlQuery(
      """
      SELECT DISTINCT stored.trace_id
      FROM file_shard_blocks stored
      WHERE stored.file_shard_date = :fileShardDate AND stored.file_shard_index = :fileShardIndex
        AND NOT EXISTS (
          SELECT 1
          FROM file_shard_blocks other
          WHERE other.trace_id = stored.trace_id
            AND (other.file_shard_date <> :fileShardDate OR other.file_shard_index <> :fileShardIndex))
      """)
  List<String> findTraceIdsStoredOnlyInFileShard(LocalDate fileShardDate, int fileShardIndex);
}
