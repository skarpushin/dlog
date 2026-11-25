package org.dlog.webapp.logs_persister;

import java.util.Collection;
import org.dlog.shared.dto.LogEventData;

public interface LogsPersistService {

  /**
   * Persist all data related to this log line.
   *
   * <p>WARNING: MUST BE CALLED IN SINGLE THREAD. Implementation is not thread safe!
   */
  void persist(LogEventData dto);

  /**
   * Persists a batch of log events, amortizing per-invocation costs (lock acquisitions, postponed
   * maintenance) over the whole batch.
   *
   * <p>Events are processed independently: a failure to persist one event is logged and does not
   * prevent the remaining events of the batch from being persisted. Callers may invoke this method
   * concurrently only when each invocation carries events of distinct trace-id shards; the
   * implementation internally serializes per shard.
   *
   * <p>The default implementation simply delegates to {@link #persist(LogEventData)} per event, so
   * custom implementations keep working without changes.
   *
   * @param events log events to persist; must not contain {@code null} elements
   */
  default void persistAll(Collection<LogEventData> events) {
    for (LogEventData event : events) {
      persist(event);
    }
  }
}
