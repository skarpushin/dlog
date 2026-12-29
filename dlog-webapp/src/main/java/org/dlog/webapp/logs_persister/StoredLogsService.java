package org.dlog.webapp.logs_persister;

import java.util.Collection;

/**
 * Deletes stored traces and file shards. A trace consists of its spans, the exception instances
 * recorded in them and the rows which say in which blocks its log lines are stored, see {@link
 * FileShardBlockDirectory}. A file shard holds the lines of many traces, so it is deleted as a
 * whole: the traces which also have lines elsewhere keep their rows. Exception hashes are shared by
 * traces, so they are deleted only together with every trace.
 */
public interface StoredLogsService {

  /**
   * Deletes the rows of the given traces from the logs index with one query per table, all in one
   * transaction: their blocks in the directory, the exception instances and the spans. The stored
   * log lines are left in place.
   *
   * @param traceIds ids of the traces whose rows must go; an empty collection changes nothing
   */
  void deleteIndexRows(Collection<String> traceIds);

  /**
   * Deletes the rows of the traces whose lines are stored only in the given file shard, in one
   * transaction. The traces which also have lines in another file shard keep their rows. The file
   * shard itself is left to the caller.
   *
   * @return the number of traces whose rows were deleted
   */
  int deleteIndexRowsOfTracesStoredOnlyInFileShard(FileShard fileShard);

  /**
   * Deletes the rows of the block directory which refer to the file shard, in one transaction. The
   * file of the shard is left to the caller, which deletes it next; a file whose rows are gone is
   * deleted by the next clean-up run without them.
   */
  void deleteFileShardIndexRows(FileShard fileShard);

  /**
   * Deletes every stored trace and file shard: all rows of the logs index in one transaction, then
   * all stored log files. A block size that is reported after the deletion leaves the stored logs
   * size starting from zero again.
   */
  void deleteAll();
}
