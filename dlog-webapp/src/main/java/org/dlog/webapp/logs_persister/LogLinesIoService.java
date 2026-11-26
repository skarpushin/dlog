package org.dlog.webapp.logs_persister;

import java.util.Collection;
import java.util.function.Function;
import org.dlog.shared.dto.LogEventData;

public interface LogLinesIoService {

  void persistLogEvent(LogEventData dto);

  /**
   * Persists a batch of log events, amortizing per-invocation costs (lock acquisitions, stream
   * maintenance) over the whole batch.
   *
   * <p>The default implementation simply delegates to {@link #persistLogEvent(LogEventData)} per
   * event, so custom implementations keep working without changes.
   *
   * @param events log events to persist
   */
  default void persistLogEvents(Collection<LogEventData> events) {
    for (LogEventData dto : events) {
      persistLogEvent(dto);
    }
  }

  /**
   * Delete files persisted for traceId
   *
   * @return total size in bytes of the deleted files, 0 if nothing was deleted
   */
  long delete(String traceId);

  /** Call this method to pump log contents to consumer */
  void pump(String traceId, Function<LogEventData, Boolean> consumer);

  /**
   * Same as {@link #pump(String, Function)}, but consumer gets each stored line as raw JSON,
   * exactly as persisted - no deserialization into {@link LogEventData} happens. Return {@code
   * false} from the consumer to stop traversing.
   */
  void pumpJson(String traceId, Function<String, Boolean> consumer);

  void deleteAll();
}
