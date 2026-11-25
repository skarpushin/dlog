package org.dlog.webapp.inbound.via_own_server.handlers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.junit.jupiter.api.Test;

/**
 * Verifies the sharded, batch-draining dispatch: every event reaches persistence exactly once,
 * callbacks always run (permit release), same-trace events keep their order, and shutdown drains
 * queued events.
 */
class ShardedPersistDispatcherTest {

  /** Records persisted batches and the order of events within each shard submission. */
  private static final class RecordingPersistService implements LogsPersistService {
    final List<LogEventData> persisted = new ArrayList<>();
    final AtomicInteger persistAllInvocations = new AtomicInteger();

    @Override
    public synchronized void persist(LogEventData dto) {
      persisted.add(dto);
    }

    @Override
    public synchronized void persistAll(Collection<LogEventData> events) {
      persistAllInvocations.incrementAndGet();
      persisted.addAll(events);
    }
  }

  private static LogEventData event(String traceId, String spanId) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(traceId);
    ret.setSpanId(spanId);
    ret.setServiceName("svc");
    ret.setServiceVersion("1");
    return ret;
  }

  @Test
  void persistsEveryEventExactlyOnceAndRunsEveryCallback() {
    RecordingPersistService service = new RecordingPersistService();
    ShardedPersistDispatcher dispatcher = new ShardedPersistDispatcher(service, 2, 10);
    try {
      int totalEvents = 25;
      Map<String, AtomicInteger> completions = new ConcurrentHashMap<>();
      for (int i = 0; i < totalEvents; i++) {
        String traceId = "trace-" + (i % 5);
        String spanId = "span-" + i;
        AtomicInteger counter = completions.computeIfAbsent(spanId, k -> new AtomicInteger());
        dispatcher.dispatch(event(traceId, spanId), () -> counter.incrementAndGet());
      }

      waitUntil(() -> service.persisted.size() == totalEvents);
      waitUntil(() -> completions.values().stream().allMatch(c -> c.get() == 1));

      assertEquals(totalEvents, service.persisted.size());
      assertEquals(25, completions.size());
    } finally {
      dispatcher.shutdown();
    }
  }

  @Test
  void workerDrainsTheWholeQueueIntoOneBatch() throws Exception {
    // The first persistAll blocks on a latch, giving the test time to queue more events while
    // the worker is busy; the next drain must pick up everything queued in one batch.
    CountDownLatch firstBatchBlocked = new CountDownLatch(1);
    CountDownLatch releaseFirstBatch = new CountDownLatch(1);
    List<Integer> batchSizes = Collections.synchronizedList(new ArrayList<>());
    LogsPersistService blockingService =
        new LogsPersistService() {
          @Override
          public synchronized void persist(LogEventData dto) {
            throw new AssertionError("batch path must be used");
          }

          @Override
          public void persistAll(java.util.Collection<LogEventData> events) {
            batchSizes.add(events.size());
            firstBatchBlocked.countDown();
            try {
              releaseFirstBatch.await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
        };

    ShardedPersistDispatcher dispatcher = new ShardedPersistDispatcher(blockingService, 1, 100);
    try {
      dispatcher.dispatch(event("trace", "span-0"), () -> {});
      // Wait until the worker took the event and is blocked inside persistAll
      assertTrue(firstBatchBlocked.await(10, TimeUnit.SECONDS));

      // Queue 49 more events while the worker cannot drain the queue
      for (int i = 1; i < 50; i++) {
        dispatcher.dispatch(event("trace", "span-" + i), () -> {});
      }
      releaseFirstBatch.countDown();

      waitUntil(() -> batchSizes.size() == 2);
      waitUntil(dispatcher::drainedAllQueues);

      assertEquals(
          List.of(1, 49), batchSizes, "the second drain must take the whole queue in one batch");
    } finally {
      releaseFirstBatch.countDown();
      dispatcher.shutdown();
    }
  }

  @Test
  void preservesOrderOfSameTraceEvents() {
    RecordingPersistService service = new RecordingPersistService();
    ShardedPersistDispatcher dispatcher = new ShardedPersistDispatcher(service, 1, 10);
    try {
      for (int i = 0; i < 20; i++) {
        dispatcher.dispatch(event("one-trace", "span-" + i), () -> {});
      }

      waitUntil(() -> service.persisted.size() == 20);
      waitUntil(() -> dispatcher.drainedAllQueues());

      for (int i = 0; i < 20; i++) {
        assertEquals("span-" + i, service.persisted.get(i).getSpanId());
      }
    } finally {
      dispatcher.shutdown();
    }
  }

  @Test
  void shutdownDrainsQueuedEventsAndRunsTheirCallbacks() {
    RecordingPersistService service = new RecordingPersistService();
    ShardedPersistDispatcher dispatcher = new ShardedPersistDispatcher(service, 2, 10);

    int submitted = 100;
    AtomicInteger completions = new AtomicInteger();
    for (int i = 0; i < submitted; i++) {
      dispatcher.dispatch(event("trace-" + i, "span-" + i), completions::incrementAndGet);
    }

    // Events still queued when shutdown runs are completed without being persisted; events
    // already taken by a worker are persisted. Either way, every callback must run.
    dispatcher.shutdown();
    waitUntil(() -> completions.get() == submitted);
    assertTrue(service.persisted.size() <= submitted);
  }

  @Test
  void handlerReleasesPermitThroughDispatcherCallback() {
    RecordingPersistService service = new RecordingPersistService();
    ShardedPersistDispatcher dispatcher = new ShardedPersistDispatcher(service, 2, 10);
    Semaphore permits = new Semaphore(1);
    LogEventDataHandler handler = new LogEventDataHandler(dispatcher, permits);
    EmbeddedChannel channel = new EmbeddedChannel(handler);
    try {
      channel.writeInbound(event("trace-1", "span-1"));

      waitUntil(() -> service.persisted.size() == 1);
      waitUntil(() -> permits.availablePermits() == 1);

      assertEquals("span-1", service.persisted.get(0).getSpanId());
    } finally {
      channel.finishAndReleaseAll();
      dispatcher.shutdown();
    }
  }

  private static void waitUntil(BooleanSupplier condition) throws IllegalStateException {
    long deadline = System.currentTimeMillis() + 10_000;
    while (!condition.getAsBoolean()) {
      if (System.currentTimeMillis() > deadline) {
        throw new AssertionError("condition not met within timeout");
      }
      try {
        Thread.sleep(10);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError("interrupted while waiting");
      }
    }
  }
}
