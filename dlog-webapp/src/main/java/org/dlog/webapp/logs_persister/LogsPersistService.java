package org.dlog.webapp.logs_persister;

import java.util.Collection;
import org.dlog.shared.dto.LogEventData;

public interface LogsPersistService {

  /**
   * Persists one log event together with the span row and the exception rows it belongs to. An
   * exception thrown while persisting the event propagates to the caller.
   */
  void persist(LogEventData dto);

  /**
   * Persists a batch of log events independently of each other. An exception thrown while
   * persisting one event is logged and does not prevent the remaining events of the batch from
   * being persisted.
   *
   * <p>Both methods of this interface are safe to call from several threads at the same time.
   * Events of one trace are always handled one at a time, and events of traces that belong to
   * different trace-id shards may be persisted concurrently.
   *
   * @param events log events to persist; must not contain {@code null} elements
   */
  void persistAll(Collection<LogEventData> events);
}
