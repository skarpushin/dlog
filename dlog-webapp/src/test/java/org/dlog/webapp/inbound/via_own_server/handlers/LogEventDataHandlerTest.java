package org.dlog.webapp.inbound.via_own_server.handlers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.channel.embedded.EmbeddedChannel;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import org.dlog.shared.dto.LogEventData;
import org.junit.jupiter.api.Test;

class LogEventDataHandlerTest {

  private static final PersistDispatcher COUNTING_DISPATCHER =
      new CountingDispatcher(new AtomicInteger());

  @Test
  void pausesReadsAndKeepsConnectionWhenPersistenceBacklogIsFull() {
    LogEventDataHandler handler = new LogEventDataHandler(COUNTING_DISPATCHER, new Semaphore(0), 1);
    EmbeddedChannel channel = new EmbeddedChannel(handler);

    channel.writeInbound(new LogEventData());

    assertTrue(channel.isOpen());
    assertFalse(channel.config().isAutoRead());
    channel.finishAndReleaseAll();
  }

  @Test
  void resumesReadsAfterPersistenceBacklogDrains() {
    Semaphore permits = new Semaphore(0);
    LogEventDataHandler handler = new LogEventDataHandler(COUNTING_DISPATCHER, permits, 1);
    EmbeddedChannel channel = new EmbeddedChannel(handler);

    channel.writeInbound(new LogEventData());
    assertFalse(channel.config().isAutoRead());

    // Simulate the backlog draining, then accept one more event; its completion resumes reads.
    permits.release(1);
    channel.writeInbound(new LogEventData());
    channel.runPendingTasks();

    assertTrue(channel.isOpen());
    assertTrue(channel.config().isAutoRead());
    channel.finishAndReleaseAll();
  }

  @Test
  void releasesPermitAfterPersistenceCompletes() {
    AtomicInteger persisted = new AtomicInteger();
    LogEventDataHandler handler =
        new LogEventDataHandler(new CountingDispatcher(persisted), new Semaphore(1));
    EmbeddedChannel channel = new EmbeddedChannel(handler);

    channel.writeInbound(new LogEventData());

    assertEquals(1, persisted.get());
    channel.finishAndReleaseAll();
  }

  /** Hands every event straight to the persistence and counts what it was given. */
  private static final class CountingDispatcher implements PersistDispatcher {
    private final AtomicInteger persisted;

    CountingDispatcher(AtomicInteger persisted) {
      this.persisted = persisted;
    }

    @Override
    public void dispatch(LogEventData event, Runnable onComplete) {
      persisted.incrementAndGet();
      onComplete.run();
    }

    @Override
    public void shutdown() {
      // nothing to stop
    }
  }
}
