package org.dlog.webapp.logs_persister;

import java.util.Collection;

/**
 * Deletes stored traces. A trace consists of its spans, the exception instances recorded in them
 * and its log files. Exception hashes are shared by traces, so they are deleted only together with
 * every trace.
 */
public interface StoredLogsService {

  /**
   * Deletes the rows of the given traces from the logs index with one query per table, all in one
   * transaction. The log files are left in place.
   *
   * @param traceIds ids of the traces whose rows must go; an empty collection changes nothing
   */
  void deleteIndexRows(Collection<String> traceIds);

  /**
   * Deletes every stored trace: all rows of the logs index in one transaction, then all log files.
   * A close of a log file that is reported after the deletion leaves the stored logs size starting
   * from zero again.
   */
  void deleteAll();
}
