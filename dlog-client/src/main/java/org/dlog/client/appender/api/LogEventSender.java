package org.dlog.client.appender.api;

import java.util.List;
import org.dlog.shared.dto.LogEventData;

public interface LogEventSender {

  void send(LogEventData logEventData);

  /**
   * Submits a batch of events for asynchronous writing.
   *
   * <p>Implementations should aggregate the whole batch into as few transport operations as
   * possible. The default implementation sends the events one by one through {@link
   * #send(LogEventData)}, which keeps a sender that implements only {@code send} working. The
   * default is kept for backwards-compatibility: a sender implemented before this method existed
   * does not have to be recompiled. A normal return means that every event was accepted for
   * asynchronous delivery, not that it was delivered or persisted. When the method throws, some
   * events may already have been accepted, and callers must treat the outcome as best effort.
   *
   * @param batch events to submit in one logical submission
   */
  default void sendBatch(List<LogEventData> batch) {
    for (LogEventData logEventData : batch) {
      send(logEventData);
    }
  }
}
