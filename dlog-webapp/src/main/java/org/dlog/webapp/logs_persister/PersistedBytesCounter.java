package org.dlog.webapp.logs_persister;

/**
 * Receives the number of bytes that newly persisted log lines occupy in storage. It is the
 * counterpart of the freed-up bytes reported when stored logs are deleted.
 */
public interface PersistedBytesCounter {
  /** Ignores all reports. */
  PersistedBytesCounter NO_OP = sizeBytes -> {};

  /**
   * Invoked once a block of log lines was written to its file shard.
   *
   * <p>Implementations must be cheap and non-blocking because they can be invoked while holding
   * persister synchronization locks.
   *
   * @param sizeBytes size of the written block in bytes, may be 0
   */
  void addPersistedBytes(long sizeBytes);
}
