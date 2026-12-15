package org.dlog.webapp.logs_persister;

import java.util.Collection;
import java.util.function.Function;
import org.dlog.shared.dto.LogEventData;

public interface LogLinesIoService {

  void persistLogEvent(LogEventData dto, long bucketMillis);

  /**
   * Persists a batch of log events, amortizing per-invocation costs (lock acquisitions, stream
   * maintenance) over the whole batch.
   *
   * <p>The default implementation simply delegates to {@link #persistLogEvent(LogEventData, long)}
   * per event, so custom implementations keep working without changes.
   *
   * @param events log events to persist
   * @param bucketMillis epoch millis used to resolve the trace's storage bucket
   */
  default void persistLogEvents(Collection<LogEventData> events, long bucketMillis) {
    for (LogEventData dto : events) {
      persistLogEvent(dto, bucketMillis);
    }
  }

  /**
   * Delete files persisted for traceId
   *
   * @return total allocated (on-disk) size in bytes of the deleted files, 0 if nothing was deleted
   */
  long delete(String traceId, long bucketMillis);

  /** Call this method to pump log contents to consumer */
  void pump(String traceId, long bucketMillis, Function<LogEventData, Boolean> consumer);

  /**
   * Same as {@link #pump(String, long, Function)}, but consumer gets each stored line as raw JSON,
   * exactly as persisted - no deserialization into {@link LogEventData} happens. Return {@code
   * false} from the consumer to stop traversing.
   */
  void pumpJson(String traceId, long bucketMillis, Function<String, Boolean> consumer);

  void deleteAll();
}
