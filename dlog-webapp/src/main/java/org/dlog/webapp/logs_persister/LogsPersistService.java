package org.dlog.webapp.logs_persister;

import org.dlog.shared.dto.LogEventData;

public interface LogsPersistService {

  /**
   * Persist all data related to this log line.
   *
   * <p>WARNING: MUST BE CALLED IN SINGLE THREAD. Implementation is not thread safe!
   */
  void persist(LogEventData dto);
}
