package org.dlog.webapp.tasks;

/**
 * Keeps stored logs within the configured size and age limits. The size pass deletes the oldest
 * closed file shards until the stored logs fit the size limit, together with the traces whose lines
 * are stored only in them; a trace which also has lines in another file shard keeps its rows. The
 * age pass deletes the traces whose root span finished more than the maximum age ago, then the file
 * shards of the dates which ended more than the maximum age ago. The file shard which is still
 * written to is never deleted. A failure to delete a single trace or file shard is isolated to it:
 * it neither aborts the run nor affects the others.
 */
public interface LogsCleanUpScheduledTask {
  /**
   * Runs one clean-up pass. The pass never throws: an exception it runs into is logged, and the
   * next pass starts over.
   */
  void cleanup();
}
