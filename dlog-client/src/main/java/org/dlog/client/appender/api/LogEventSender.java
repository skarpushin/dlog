package org.dlog.client.appender.api;

import java.util.List;
import org.dlog.shared.dto.LogEventData;

public interface LogEventSender {

  void send(LogEventData logEventData);

  /**
   * Submits a batch of events for asynchronous writing.
   *
   * <p>Implementations should aggregate the whole batch into as few transport operations as
   * possible; the default implementation simply delegates to {@link #send(LogEventData)} per event,
   * so custom senders keep working without changes. A normal return means every event was accepted
   * for asynchronous delivery, not that it was delivered or persisted. When the method throws, some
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
