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
   * @param events log events to persist
   * @param bucketMillis epoch millis used to resolve the trace's storage bucket
   */
  void persistLogEvents(Collection<LogEventData> events, long bucketMillis);

  /**
   * Deletes the files persisted for the given trace.
   *
   * @return total size in bytes of the deleted files, 0 if nothing was deleted
   * @throws RuntimeException when a file cannot be deleted
   */
  long delete(String traceId, long bucketMillis);

  /**
   * Pumps the stored log events of the given trace to the consumer, which returns {@code false} to
   * stop the traversal. The traversal also ends without an exception at the first line which cannot
   * be deserialized, at an exception of the consumer, and at a file which cannot be read up to its
   * end, as it is the case while the file is still being written to; the consumer has received
   * every event before that point.
   */
  void pump(String traceId, long bucketMillis, Function<LogEventData, Boolean> consumer);

  /**
   * Pumps the log contents to the consumer like {@link #pump(String, long, Function)}, but the
   * consumer receives each stored line as raw JSON, exactly as persisted, with no deserialization
   * into {@link LogEventData}. The traversal ends like the one of {@link #pump(String, long,
   * Function)} at an exception of the consumer and at a file which cannot be read up to its end.
   */
  void pumpJson(String traceId, long bucketMillis, Function<String, Boolean> consumer);

  /** Deletes every stored log file. A failure to delete them is logged. */
  void deleteAll();
}
