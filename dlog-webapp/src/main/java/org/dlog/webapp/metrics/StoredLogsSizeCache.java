package org.dlog.webapp.metrics;

import org.dlog.webapp.logs_persister.PersistedBytesCounter;

/**
 * Maintains an in-memory running total of the sizes of the stored log files. The total is seeded
 * with one recursive walk when the application starts, then updated when blocks of log lines are
 * written and file shards are deleted. Lines which are still pending in memory are not counted
 * until their block is written; external file changes can leave the total inaccurate until the next
 * restart. Directory allocation is not included. If nobody has seeded the cache yet, the size is
 * calculated on the spot.
 */
public interface StoredLogsSizeCache extends PersistedBytesCounter {

  /**
   * Calculates the stored logs size from the current contents of the logs directory and replaces
   * the snapshot with the result. The walk is never performed concurrently.
   *
   * <p>A walk which fails is logged and does not fail the caller: the snapshot taken before stays
   * in place, or the size is reported as zero when there is none. The size only limits how much the
   * clean-up task deletes, so a storage which cannot be measured at the moment must not stop the
   * scheduler which seeds the size.
   */
  void refresh();

  /**
   * Returns the most recent snapshot of the stored logs size, calculating it on the spot if it has
   * never been seeded yet.
   */
  StoredLogsSizeSnapshot get();

  /**
   * Adjusts the cached snapshot by subtracting the given number of bytes without re-scanning the
   * directory. Consumers that delete stored logs themselves (the clean-up task) report the bytes
   * they freed this way so later clean-up runs start from the adjusted total rather than deleting
   * the same excessive amount repeatedly. Does nothing if the size was never seeded or {@code
   * bytes} is not positive; the reported size never goes below zero.
   */
  void subtractFreedBytes(long bytes);

  /** Clears the snapshot so the next read re-seeds from the current contents of the directory. */
  void reset();
}
