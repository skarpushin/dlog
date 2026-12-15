package org.dlog.webapp.logs_persister;

/**
 * Receives the number of bytes that newly persisted log files occupy in storage. Counterpart of
 * freed-up bytes reported when stored logs are deleted.
 */
public interface PersistedBytesCounter {
  /** Counter that ignores all reports. */
  PersistedBytesCounter NO_OP = allocatedBytes -> {};

  /**
   * Invoked once a log file was fully written and closed.
   *
   * <p>Implementations must be cheap and non-blocking because they can be invoked while holding
   * persister synchronization locks.
   *
   * @param allocatedBytes allocated (on-disk) size of the closed file, may be 0
   */
  void addPersistedBytes(long allocatedBytes);
}
