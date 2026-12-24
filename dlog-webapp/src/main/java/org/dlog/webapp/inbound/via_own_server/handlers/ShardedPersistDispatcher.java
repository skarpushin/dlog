package org.dlog.webapp.inbound.via_own_server.handlers;

import com.google.common.base.Preconditions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.PersistThreads;
import org.dlog.webapp.utils.TraceIdShards;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Persists log events via one dedicated worker per trace-id shard.
 *
 * <p>Each worker drains up to {@code maxBatch} events from its own queue and submits them through
 * {@link LogsPersistService#persistAll}, so one batch costs one shard lock acquisition and one
 * maintenance check instead of one per event. Events of the same trace always map to the same
 * worker, which keeps their processing order. Worker count and batch size are configurable so the
 * persistence parallelism can be tuned per deployment.
 */
public class ShardedPersistDispatcher implements PersistDispatcher {
  /** Default number of shard workers. */
  public static final int DEFAULT_SHARDS = 4;

  /** Default maximum number of events persisted in one batch by one worker. */
  public static final int DEFAULT_MAX_BATCH = 100;

  private static final Logger log = LoggerFactory.getLogger(ShardedPersistDispatcher.class);

  private final int maxBatch;
  private final LinkedBlockingQueue<PendingEvent>[] queues;
  private final Thread[] workers;
  private volatile boolean isShutdown;

  public ShardedPersistDispatcher(LogsPersistService logsPersistService) {
    this(logsPersistService, DEFAULT_SHARDS, DEFAULT_MAX_BATCH);
  }

  @SuppressWarnings("unchecked")
  public ShardedPersistDispatcher(LogsPersistService logsPersistService, int shards, int maxBatch) {
    Preconditions.checkNotNull(logsPersistService, "logsPersistService required");
    Preconditions.checkArgument(shards >= 1, "shards must be >= 1");
    Preconditions.checkArgument(maxBatch >= 1, "maxBatch must be >= 1");
    this.maxBatch = maxBatch;

    this.queues = new LinkedBlockingQueue[shards];
    this.workers = new Thread[shards];
    for (int i = 0; i < shards; i++) {
      queues[i] = new LinkedBlockingQueue<>();
      workers[i] =
          new Thread(
              workerLoop(queues[i], logsPersistService), PersistThreads.NAME_PREFIX + "shard-" + i);
      workers[i].setDaemon(true);
      workers[i].start();
    }
  }

  @Override
  public void dispatch(LogEventData event, Runnable onComplete) {
    if (isShutdown) {
      // Server is stopping; release the caller's permit so its connection can drain cleanly.
      onComplete.run();
      return;
    }

    int shard = TraceIdShards.shardFor(event.getTraceId(), queues.length);
    // Queue is unbounded, so offer only fails on a shutdown race; completing the callback keeps
    // the in-flight permit accounting consistent in that case too.
    if (!queues[shard].offer(new PendingEvent(event, onComplete))) {
      onComplete.run();
    }
  }

  @Override
  public void shutdown() {
    isShutdown = true;
    for (Thread worker : workers) {
      worker.interrupt();
    }
    // Events still queued will never be picked up; complete them so permits are not leaked.
    for (LinkedBlockingQueue<PendingEvent> queue : queues) {
      PendingEvent pending;
      while ((pending = queue.poll()) != null) {
        complete(pending);
      }
    }
  }

  /** Reports whether every shard queue is fully drained; package-visible test hook. */
  boolean drainedAllQueues() {
    for (LinkedBlockingQueue<PendingEvent> queue : queues) {
      if (!queue.isEmpty()) {
        return false;
      }
    }
    return true;
  }

  private Runnable workerLoop(LinkedBlockingQueue<PendingEvent> queue, LogsPersistService service) {
    return () -> {
      List<PendingEvent> batch = new ArrayList<>(maxBatch);
      try {
        while (!isShutdown) {
          batch.add(queue.take()); // blocks when the shard has no work
          queue.drainTo(batch, maxBatch - 1);
          persistBatch(service, batch);
          batch.clear();
        }
      } catch (InterruptedException e) {
        // shutdown requested
      }
    };
  }

  private void persistBatch(LogsPersistService service, List<PendingEvent> batch) {
    try {
      List<LogEventData> events = new ArrayList<>(batch.size());
      for (PendingEvent pending : batch) {
        events.add(pending.event());
      }
      service.persistAll(events);
    } catch (Exception e) {
      // persistAll isolates failures per event; this guards against unexpected dispatch-level
      // errors so completion callbacks (permit release) always run
      log.warn("Batch persist failed; {} events affected", batch.size(), e);
    } finally {
      for (PendingEvent pending : batch) {
        complete(pending);
      }
    }
  }

  private void complete(PendingEvent pending) {
    try {
      pending.onComplete().run();
    } catch (Exception e) {
      log.warn("Persist completion callback failed", e);
    }
  }

  /** One event taken from a shard queue, with the callback to run once it is persisted. */
  private record PendingEvent(LogEventData event, Runnable onComplete) {}
}
