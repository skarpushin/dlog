package org.dlog.webapp.tasks;

/**
 * Keeps stored logs within the configured size and age limits. It deletes whole traces, oldest
 * first, until the stored logs fit both limits, and removes the files of traces that are already
 * gone from the database. A failure to delete the files of a single trace is isolated to that
 * trace: it neither aborts the run nor affects the other traces.
 */
public interface LogsCleanUpScheduledTask {
  /**
   * Runs one clean-up pass. The pass never throws: an exception it runs into is logged, and the
   * next pass starts over.
   */
  void cleanup();
}
