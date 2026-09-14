package org.dlog.webapp.inbound.via_own_server.handlers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.netty.channel.embedded.EmbeddedChannel;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import org.dlog.shared.dto.LogEventData;
import org.junit.jupiter.api.Test;

class LogEventDataHandlerTest {

  @Test
  void closesConnectionWhenPersistenceBacklogIsFull() {
    LogEventDataHandler handler =
        new LogEventDataHandler(data -> {}, Runnable::run, new Semaphore(0));
    EmbeddedChannel channel = new EmbeddedChannel(handler);

    channel.writeInbound(new LogEventData());

    assertFalse(channel.isOpen());
  }

  @Test
  void releasesPermitAfterPersistenceCompletes() {
    AtomicInteger persisted = new AtomicInteger();
    LogEventDataHandler handler =
        new LogEventDataHandler(
            data -> persisted.incrementAndGet(), Runnable::run, new Semaphore(1));
    EmbeddedChannel channel = new EmbeddedChannel(handler);

    channel.writeInbound(new LogEventData());

    assertEquals(1, persisted.get());
    channel.finishAndReleaseAll();
  }
}
