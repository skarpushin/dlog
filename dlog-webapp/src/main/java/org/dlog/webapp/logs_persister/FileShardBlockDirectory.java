package org.dlog.webapp.logs_persister;

import java.util.Collection;
import java.util.List;
import org.dlog.webapp.db.rows.FileShardBlockRow;

/**
 * The directory of the blocks of the file shards, kept in the {@code file_shard_blocks} table. For
 * every block which was written it records, for each trace which has lines in it, where the block
 * starts in its file shard, so that the lines of one trace are read without decompressing the whole
 * shard, see {@link LogLinesIoService}.
 */
public interface FileShardBlockDirectory {

  /**
   * Records a block which was written to the end of its file shard, with one row per trace.
   *
   * @param fileShard the shard whose file the block was appended to
   * @param blockOffset the offset of the block in the file of the shard, in bytes
   * @param compressedSize the size of the block in the file, in bytes
   * @param traceIds the traces which have lines in the block; a trace is recorded once for the
   *     block however many lines it has in it
   */
  void addBlock(
      FileShard fileShard, long blockOffset, int compressedSize, Collection<String> traceIds);

  /**
   * Finds the blocks of the file shard, each once, in the order in which they are stored in its
   * file. The rows do not name a trace.
   *
   * @return the blocks, an empty list when the directory holds no block of the shard
   */
  List<FileShardBlockRow> findBlocks(FileShard fileShard);

  /**
   * Finds the rows which say in which blocks the lines of the traces are stored, in the order of
   * the file shards and of the blocks in their files. A trace which has no stored lines has no row.
   *
   * @param traceIds the traces; an empty collection yields an empty list
   * @return one row per trace and block which holds lines of the trace
   */
  List<FileShardBlockRow> findBlocksOfTraces(Collection<String> traceIds);
}
