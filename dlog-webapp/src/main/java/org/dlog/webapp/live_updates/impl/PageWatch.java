package org.dlog.webapp.live_updates.impl;

import com.google.common.base.Preconditions;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.PersistedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * One page which watches for what the persister stores, see {@link LiveUpdatesRegistryImpl}. The
 * thread of the persister only hands over what it stored; the page then sends one update per batch
 * interval at most, on a thread of the executor, so that a burst of stored logs costs one update.
 *
 * <p>What the persister reported is collected until its update goes out. When more is pending than
 * {@link LiveUpdatesRegistryImpl#MAX_PENDING_CHANGES} changes, the stream ends instead of sending
 * an update: the browser connects again, and the new stream brings the page up to date.
 */
abstract class PageWatch {

  private static final Logger log = LoggerFactory.getLogger(PageWatch.class);

  /** Names the action of the DLog span which wraps the update of a page. */
  private static final String UPDATE_ACTION = "stream live updates to a page";

  private final ScheduledExecutorService executor;
  private final long batchIntervalMillis;
  private final WatchRegistry watchRegistry;

  private final ConcurrentLinkedQueue<ChangeBatch> pendingBatches = new ConcurrentLinkedQueue<>();
  private final AtomicInteger pendingChanges = new AtomicInteger();
  private final AtomicBoolean updateScheduled = new AtomicBoolean(false);
  private final AtomicBoolean connected = new AtomicBoolean(false);

  /**
   * Tells whether the first update of the stream went out. The persister may report changes from
   * the moment the page watches, which is before its stream opens, and those go out only after the
   * first update brought the page up to date.
   */
  private volatile boolean pageBroughtUpToDate;

  private volatile boolean overflowed;
  private volatile SseEmitter emitter;

  /**
   * @param executor runs the updates of the page, one at a time
   * @param batchIntervalMillis the shortest time between two updates of the page
   * @param watchRegistry the registry which forgets the page once its stream ended
   */
  PageWatch(
      ScheduledExecutorService executor, long batchIntervalMillis, WatchRegistry watchRegistry) {
    Preconditions.checkArgument(executor != null, "executor must not be null");
    Preconditions.checkArgument(
        batchIntervalMillis >= 0, "batchIntervalMillis must be >= 0: " + batchIntervalMillis);
    Preconditions.checkArgument(watchRegistry != null, "watchRegistry must not be null");
    this.executor = executor;
    this.batchIntervalMillis = batchIntervalMillis;
    this.watchRegistry = watchRegistry;
  }

  /**
   * Opens the stream of the page: from now on events reach the page, and the stream ends when the
   * page goes away. The first update brings the page up to date before anything the persister
   * reported goes out.
   *
   * @param emitter carries the stream to the page
   */
  void start(SseEmitter emitter) {
    Preconditions.checkArgument(emitter != null, "emitter must not be null");
    this.emitter = emitter;
    emitter.onCompletion(this::browserDisconnected);
    emitter.onTimeout(this::browserDisconnected);
    emitter.onError(failure -> browserDisconnected());
    connected.set(true);
    sendPageState();
    pageBroughtUpToDate = true;
    scheduleUpdate();
  }

  /** Collects the events whose lines the persister stored. */
  void eventsStored(List<PersistedEvent> events) {
    enqueue(ChangeBatch.ofEvents(events));
  }

  /** Collects the span rows which the persister wrote. */
  void spanRowsWritten(List<SpanRow> spanRows) {
    enqueue(ChangeBatch.ofRows(spanRows));
  }

  /**
   * Sends one event to the page. The event is dropped when the page is gone, and a stream which
   * cannot be written to anymore ends.
   */
  void sendEvent(SseEmitter.SseEventBuilder event) {
    if (!connected.get()) {
      return;
    }
    try {
      emitter.send(event);
    } catch (IOException | IllegalStateException e) {
      // The page went away: the servlet container reports it through the callbacks of the emitter
      // as well
      log.debug("The stream of live updates of a page ended", e);
      browserDisconnected();
    }
  }

  /**
   * Ends the stream with what went out so far. The browser connects again, and the new stream
   * brings the page up to date, which is what a page needs after it missed an update.
   */
  void endStream() {
    emitter.complete();
  }

  /** Brings the page up to date with the first event or events of its stream. */
  abstract void sendPageState();

  /**
   * Sends what the persister reported since the last update of the page.
   *
   * @param batches what the persister reported, in the order of the reports
   */
  protected abstract void sendUpdate(List<ChangeBatch> batches);

  private void enqueue(ChangeBatch batch) {
    pendingBatches.add(batch);
    if (pendingChanges.addAndGet(batch.size()) > LiveUpdatesRegistryImpl.MAX_PENDING_CHANGES) {
      overflowed = true;
    }
    scheduleUpdate();
  }

  /** Schedules the update which sends what is pending, unless one is on its way already. */
  private void scheduleUpdate() {
    if (pageBroughtUpToDate
        && connected.get()
        && !pendingBatches.isEmpty()
        && updateScheduled.compareAndSet(false, true)) {
      executor.schedule(this::update, batchIntervalMillis, TimeUnit.MILLISECONDS);
    }
  }

  private void update() {
    try {
      // Runs on a thread of the executor, where no span is current: each update gets a root span
      DLogContextHolder.nestedSpanRunner()
          .withLogger(log)
          .runNoThrow(UPDATE_ACTION, this::updatePage);
    } finally {
      updateScheduled.set(false);
      scheduleUpdate();
    }
  }

  private void updatePage() {
    List<ChangeBatch> batches = takePendingBatches();
    if (batches.isEmpty()) {
      return;
    }
    if (overflowed) {
      overflowed = false;
      takePendingBatches();
      log.warn(
          "More than {} stored changes were pending for a page, its stream starts anew",
          LiveUpdatesRegistryImpl.MAX_PENDING_CHANGES);
      endStream();
      return;
    }
    try {
      sendUpdate(batches);
    } catch (Exception e) {
      // The page missed this update: the new stream of the page brings it up to date
      log.warn("Updating a page with what the persister stored failed, its stream starts anew", e);
      endStream();
    }
  }

  /** Takes every batch which is pending and returns them in the order they were collected. */
  List<ChangeBatch> takePendingBatches() {
    List<ChangeBatch> ret = new ArrayList<>();
    int changes = 0;
    ChangeBatch batch;
    while ((batch = pendingBatches.poll()) != null) {
      ret.add(batch);
      changes += batch.size();
    }
    pendingChanges.addAndGet(-changes);
    return ret;
  }

  /** Forgets the page, which is what its stream ending requires. */
  private void browserDisconnected() {
    connected.set(false);
    watchRegistry.forget(this);
  }
}
