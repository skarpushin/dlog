package org.dlog.webapp.own_logs.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.inbound.via_own_server.handlers.PersistDispatcher;
import org.junit.jupiter.api.Test;

class OwnLogEventSenderImplTest {

  @Test
  void sendBatch_handsEveryEventToThePersistDispatcher() {
    // GIVEN
    RecordingPersistDispatcher persistDispatcher = new RecordingPersistDispatcher();
    OwnLogEventSenderImpl sender = new OwnLogEventSenderImpl(persistDispatcher);
    LogEventData first = new LogEventData();
    LogEventData second = new LogEventData();

    // WHEN
    sender.sendBatch(List.of(first, second));

    // THEN
    assertEquals(List.of(first, second), persistDispatcher.dispatchedEvents);
  }

  @Test
  void send_handsTheEventToThePersistDispatcher() {
    // GIVEN
    RecordingPersistDispatcher persistDispatcher = new RecordingPersistDispatcher();
    OwnLogEventSenderImpl sender = new OwnLogEventSenderImpl(persistDispatcher);
    LogEventData event = new LogEventData();

    // WHEN
    sender.send(event);

    // THEN
    assertEquals(List.of(event), persistDispatcher.dispatchedEvents);
  }

  /** Remembers the events given to it and completes each of them at once. */
  private static final class RecordingPersistDispatcher implements PersistDispatcher {
    private final List<LogEventData> dispatchedEvents = new ArrayList<>();

    @Override
    public void dispatch(LogEventData event, Runnable onComplete) {
      dispatchedEvents.add(event);
      onComplete.run();
    }

    @Override
    public void shutdown() {}
  }
}
