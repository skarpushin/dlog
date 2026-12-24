package org.dlog.client.appender.core;

import com.google.common.base.Preconditions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.appender.api.LogEventDataAdapterFactory;
import org.dlog.client.appender.api.LogEventDataMapper;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.LogEventSenderConnectionStatus;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.netty.ExceptionUtils;

/**
 * Logging-framework-neutral async batching dispatcher shared by every DLog appender backend
 * (Log4j2, Logback, ...).
 *
 * @param <T> logging framework event type queued for dispatch
 */
public class AsyncBatchingEventDispatcher<T> {

  /** Outcome of one attempt by the sender loop to dispatch a queued event. */
  private enum SendOutcome {
    /** Reports that the sender accepted the batch or that there was nothing to send. */
    DISPATCHED,
    /**
     * Reports that the sender is temporarily not ready to accept events, so the loop retries after
     * a short delay.
     */
    SENDER_BUSY,
    /** Reports that the submission failed, so the loop retries after the long failure delay. */
    SEND_FAILED
  }

  /**
   * Bridge to the appender hosting this dispatcher.
   *
   * <p>Hosts own their publicly configurable fields, so the dispatcher consults every accessor
   * live. A dependency or setting that is replaced mid-run takes effect on the next loop iteration
   * without re-registering the dispatcher.
   *
   * @param <T> logging framework event type queued for dispatch
   */
  public interface Host<T> {
    LogEventDataAdapterFactory<T> logEventDataAdapterFactory();

    LogEventSender logEventSender();

    LogEventDataMapper logEventDataMapper();

    /** Returns the configured pending-event memory bound used for warnings and discards. */
    long tooManyPendingMessagesThreshold();

    /** Returns the configured retry delay after a failed submission. */
    int delayWhenSendFailedMillis();

    /** Returns the configured retry delay for a sender that is not ready to accept. */
    int delayWhenSenderNotReadyMillis();

    /** Returns the configured maximum number of queued events per sender submission. */
    int sendBatchSize();

    /** Returns whether the sender loop has been asked to stop. */
    boolean isInterruptThread();

    /**
     * Sets the sender-loop stop flag. The host owns the flag so application code and tests can
     * control loop termination through the host's own public field.
     *
     * @param isInterruptThread {@code true} to ask the sender loop to stop, {@code false} to allow
     *     it to run again
     */
    void setInterruptThread(boolean isInterruptThread);

    /** Returns the name of the sender thread that {@link #enable()} creates. */
    String senderThreadName();
  }

  /** Monitor used to wake the sender thread when an event is appended. */
  protected final Object waiterSync = new Object();

  /** Background thread that drains {@link #logEvents}; {@code null} when it is not running. */
  protected volatile Thread senderThread;

  /**
   * Prevents a series of failed submissions from printing its warning more than once before a
   * submission succeeds.
   */
  protected volatile boolean isSendFailureLogged;

  /** Prevents repeated threshold warnings until the pending count falls below the threshold. */
  // Every logging thread evaluates this flag concurrently, so it is an atomic guard; a plain
  // check-then-act boolean would let all of them pass the check before any of them sets it.
  protected final AtomicBoolean isTooManyPendingMessagesWarnWritten = new AtomicBoolean(false);

  /**
   * Whether new events are accepted into the in-memory buffer.
   *
   * <p>Buffering starts enabled so startup events can be retained before the sender dependencies
   * and connection are ready. Disabling the appender intentionally stops accepting new events; it
   * does not attempt to guarantee delivery of events already accepted by an asynchronous sender.
   */
  protected volatile boolean isBufferingEvents = true;

  /** Thread-safe best-effort queue of logging events awaiting local submission. */
  protected ConcurrentLinkedDeque<T> logEvents = new ConcurrentLinkedDeque<>();

  /** Number of events accepted from the logging framework, including later dispatched or lost. */
  protected AtomicLong scheduledEvents = new AtomicLong(0L);

  /** Number of events handed to the sender; this means asynchronous acceptance, not persistence. */
  protected long dispatchedEvents = 0L;

  /** Number of events removed because the local pending-event bound was exceeded. */
  protected long discardedEvents = 0L;

  private final Host<T> host;

  protected final Runnable logSender =
      new Runnable() {
        /** Drains the local queue until disabled or interrupted, waiting when it is empty. */
        @Override
        public void run() {
          try {
            while (!host.isInterruptThread()) {
              drainQueuedEvents();

              // now wait until more data available
              waitForEvents();
            }
          } catch (InterruptedException ignored) {
            System.err.println("DLog sender thread interrupted");
            // no issue
          } finally {
            senderThread = null;
          }
        }
      };

  /**
   * Submits the queued events batch by batch until the queue is empty or the host asks to stop. A
   * batch the sender did not accept is followed by the retry delay of the reported outcome.
   */
  private void drainQueuedEvents() throws InterruptedException {
    while (!host.isInterruptThread() && !logEvents.isEmpty()) {
      SendOutcome outcome = sendBatched();
      if (outcome == SendOutcome.SENDER_BUSY) {
        waitForProgress(host.delayWhenSenderNotReadyMillis());
      } else if (outcome == SendOutcome.SEND_FAILED) {
        waitForProgress(host.delayWhenSendFailedMillis());
      }
    }
  }

  /** Waits until events are appended or the host asks the sender loop to stop. */
  private void waitForEvents() throws InterruptedException {
    synchronized (waiterSync) {
      while (logEvents.isEmpty() && !host.isInterruptThread()) {
        waiterSync.wait(2000, 0);
      }
    }
  }

  /**
   * Creates a dispatcher driven by the given host.
   *
   * @param host bridge providing live access to the hosting appender's dependencies and settings
   */
  public AsyncBatchingEventDispatcher(Host<T> host) {
    this.host = host;
  }

  /**
   * Returns the monitor this dispatcher waits and is notified on, so hosts (and their tests) can
   * wake a manually started sender loop through the very same object.
   *
   * @return the waiter monitor shared with the sender loop
   */
  public Object waiterSync() {
    return waiterSync;
  }

  /**
   * Returns the sender loop for manual execution (for example on a caller-controlled thread in
   * tests). The regular path is {@link #enable()}, which starts it on a dedicated daemon thread.
   *
   * @return the sender loop runnable
   */
  public Runnable logSender() {
    return logSender;
  }

  /**
   * Returns the number of events not yet dispatched or discarded by this dispatcher.
   *
   * <p>The value describes the local accounting only. Events already accepted by an asynchronous
   * sender are counted as dispatched even if a later network failure loses them.
   *
   * @return current locally pending event count
   */
  public long getLogEventsCountPendingDispatch() {
    return scheduledEvents.get() - dispatchedEvents - discardedEvents;
  }

  /**
   * Returns the number of events accepted by the configured sender.
   *
   * <p>This is not a server receipt or persistence acknowledgement because {@link LogEventSender}
   * is asynchronous.
   *
   * @return cumulative locally dispatched count
   */
  public long getDispatchedEvents() {
    return dispatchedEvents;
  }

  /**
   * Returns the number of events discarded after the local memory threshold was exceeded.
   *
   * @return cumulative discarded count since the last disable/reset
   */
  public long getDiscardedEvents() {
    return discardedEvents;
  }

  /**
   * Adds an event to the local queue and wakes the sender thread.
   *
   * <p>This method intentionally performs only cheap queueing work on the logging caller's thread.
   * Conversion, network interaction, retry delays, and threshold discards happen on the sender
   * thread so application logging is not held up by network faults.
   *
   * @param event logging event to buffer for dispatch
   */
  public void append(T event) {
    if (!isBufferingEvents) {
      return;
    }

    // NOTE: If traceId happens to be missing, we'll populate it based on thread ID later on.
    // We do not want to do this now because we do not want to slow down main execution flow even a
    // bit

    long scheduled = scheduledEvents.incrementAndGet();
    displayWarningIfAny(scheduled);

    boolean wasQueueEmpty = logEvents.isEmpty();
    logEvents.offer(event);

    // Notify only on the empty-to-non-empty transition: the sender thread drains in a tight loop
    // while events are queued, so per-append notifications would only add contention.
    if (wasQueueEmpty) {
      synchronized (waiterSync) {
        waiterSync.notifyAll();
      }
    }
  }

  /**
   * Attempts to submit a batch of queued events to the sender.
   *
   * <p>Up to {@code sendBatchSize} events are drained from the queue, converted, and submitted
   * through one {@link LogEventSender#sendBatch(List)} call, so per-submission sender costs (locks,
   * validation, flushes) are amortized over the whole batch. The drained events are returned to the
   * front of the queue in their original order when conversion or submission throws. A sender may
   * reject while disconnected, unwritable, or at its in-flight limit; in those cases the caller
   * retries after a delay that depends on the reported outcome, and a readiness-aware sender can
   * cut that delay short through its {@link LogEventSenderConnectionStatus#setSenderReadyCallback}
   * notification. Once a sender accepts a batch, this dispatcher considers its events dispatched
   * even though they may still be lost if the connection fails.
   *
   * <p>For a sender that also implements {@link LogEventSenderConnectionStatus}, this dispatcher
   * follows the readiness protocol documented on that interface and clamps the drained batch to the
   * {@link LogEventSenderConnectionStatus#getAvailableWriteSlots() available write slots}.
   *
   * @return the outcome describing which retry delay, if any, the caller should apply
   */
  private SendOutcome sendBatched() {
    int maxBatch = Math.max(1, host.sendBatchSize());
    LogEventSender logEventSender = host.logEventSender();
    if (logEventSender instanceof LogEventSenderConnectionStatus status) {
      // NOTE: Not all senders can cheaply test if connection is available
      int availableSlots = status.isCanSend() ? status.getAvailableWriteSlots() : 0;
      if (availableSlots <= 0) {
        discardEventsIfNeeded();
        return SendOutcome.SENDER_BUSY;
      }
      maxBatch = Math.min(maxBatch, availableSlots);
    }

    List<T> drained = new ArrayList<>(maxBatch);
    T next;
    while (drained.size() < maxBatch && (next = logEvents.poll()) != null) {
      drained.add(next);
    }

    if (drained.isEmpty()) {
      isTooManyPendingMessagesWarnWritten.set(false);
      return SendOutcome.DISPATCHED;
    }

    try {
      List<LogEventData> batch = new ArrayList<>(drained.size());
      for (T event : drained) {
        LogEventDataAdapter logEventDataAdapter =
            host.logEventDataAdapterFactory().createAdapter(event);
        batch.add(host.logEventDataMapper().map(logEventDataAdapter));
      }
      // A successful send only means that the sender accepted the events asynchronously. The
      // sender may reject the batch when its network channel is unwritable or its in-flight limit
      // is full.
      logEventSender.sendBatch(batch);
      dispatchedEvents += batch.size();
      isSendFailureLogged = false;
      return SendOutcome.DISPATCHED;
    } catch (Throwable e) {
      requeueInOriginalOrder(drained); // return back to queue since dispatch failed
      logSendFailure(e);
      discardEventsIfNeeded();
      return SendOutcome.SEND_FAILED;
    }
  }

  /**
   * Returns drained events to the front of the queue preserving their original dispatch order.
   *
   * @param drained events previously taken from the queue head, in queue order
   */
  private void requeueInOriginalOrder(List<T> drained) {
    for (int i = drained.size() - 1; i >= 0; i--) {
      logEvents.offerFirst(drained.get(i));
    }
  }

  /**
   * Prints one warning per series of failed submissions until a submission succeeds again.
   *
   * <p>The warning carries the messages of the whole cause chain and no stack trace: a server which
   * cannot be reached fails every submission, and the stack trace of such a failure is of no help
   * to the application whose log receives the warning.
   *
   * @param e exception raised by conversion or submission
   */
  private void logSendFailure(Throwable e) {
    if (!isSendFailureLogged) {
      System.err.println(
          "Sending logs to remote storage failed. " + ExceptionUtils.getAllMessagesRaw(e));
      isSendFailureLogged = true;
    }
  }

  /**
   * Drops oldest queued events until the configured local memory bound is satisfied.
   *
   * <p>Dropping is deliberate best-effort behavior. Protecting the application from unbounded
   * memory growth takes precedence over retaining every log line during a prolonged outage.
   */
  private void discardEventsIfNeeded() {
    while (getLogEventsCountPendingDispatch() > host.tooManyPendingMessagesThreshold()) {
      if (logEvents.poll() == null) {
        break;
      }
      discardedEvents++;
    }
  }

  /**
   * Waits at most the given delay for a reason to retry sooner than the timeout.
   *
   * <p>The wait is bounded by {@code delayMillis} but ends early when a readiness callback fires
   * ({@link LogEventSenderConnectionStatus#setSenderReadyCallback}) or, while the queue is empty,
   * when a new event is appended. An interrupt ends the wait without a report: {@link
   * #stopThread(long, TimeUnit)} interrupts the thread to stop it, and the loop stops when it sees
   * the stop flag.
   *
   * @param delayMillis maximum wait duration in milliseconds
   */
  protected void waitForProgress(long delayMillis) {
    try {
      synchronized (waiterSync) {
        waiterSync.wait(delayMillis);
      }
    } catch (InterruptedException ignored) {
      // no need to handle this exception; the loop re-checks isInterruptThread
    }
  }

  /**
   * Wakes the sender thread because the sender reported it can accept events again.
   *
   * <p>Registered as the {@link LogEventSenderConnectionStatus#setSenderReadyCallback} when the
   * sender supports readiness notifications; notifying with no waiter is harmless.
   */
  private void notifySenderReady() {
    synchronized (waiterSync) {
      waiterSync.notifyAll();
    }
  }

  /**
   * Prints one warning when the pending count reaches the configured threshold.
   *
   * @param scheduledEventsCount current total accepted-from-framework count
   */
  private void displayWarningIfAny(long scheduledEventsCount) {
    long pending = scheduledEventsCount - dispatchedEvents - discardedEvents;
    if (pending >= host.tooManyPendingMessagesThreshold()
        && isTooManyPendingMessagesWarnWritten.compareAndSet(false, true)) {
      System.err.println(
          "WARNING: " + pending + " log events pending dispatch and cannot be delivered to DLog");
    }
  }

  /**
   * Disables buffering, stops the sender thread, resets counters, and clears queued events.
   *
   * <p>This operation is intentionally lossy for events still held locally. It is intended for
   * lifecycle reconfiguration, where promptly releasing the appender's resources is more useful
   * than waiting for a possibly unavailable remote server.
   */
  public void disable() {
    isBufferingEvents = false;

    LogEventSender logEventSender = host.logEventSender();
    if (logEventSender instanceof LogEventSenderConnectionStatus status) {
      status.setSenderReadyCallback(null);
    }

    if (senderThread != null) {
      stopThread(5, TimeUnit.SECONDS);
    }

    scheduledEvents.set(0);
    dispatchedEvents = 0;
    discardedEvents = 0;
    logEvents.clear();
  }

  /**
   * Enables buffering and starts the daemon sender thread.
   *
   * <p>All dependencies must be injected through the host before this method is called. The
   * preconditions prevent a background thread from repeatedly failing because configuration is
   * incomplete.
   *
   * @throws IllegalStateException if the appender is already enabled or a dependency is missing
   */
  public void enable() {
    Preconditions.checkState(senderThread == null, "Logger already enabled");
    Preconditions.checkState(
        host.logEventDataAdapterFactory() != null,
        "logEventDataAdapterFactory must be injected before calling enable()");
    Preconditions.checkState(
        host.logEventSender() != null, "logEventSender must be injected before calling enable()");
    Preconditions.checkState(
        host.logEventDataMapper() != null,
        "logEventDataMapper must be injected before calling enable()");

    isBufferingEvents = true;
    host.setInterruptThread(false);

    LogEventSender logEventSender = host.logEventSender();
    if (logEventSender instanceof LogEventSenderConnectionStatus status) {
      // Let the sender wake the sender thread as soon as it becomes ready again instead of
      // waiting out the full busy/failure delay every time.
      status.setSenderReadyCallback(this::notifySenderReady);
    }

    senderThread = new Thread(logSender, host.senderThreadName());
    senderThread.setDaemon(true);
    senderThread.start();
  }

  /**
   * Interrupts and joins the sender thread, if one is running.
   *
   * <p>Stopping is best effort: queued events are not synchronously drained because shutdown must
   * not block the application indefinitely on a failed network connection. An interrupt of the
   * joining thread is not reported either: it only means that this thread was asked to stop
   * waiting.
   *
   * @param timeout maximum join duration
   * @param timeUnit unit of {@code timeout}
   */
  public void stopThread(long timeout, TimeUnit timeUnit) {
    host.setInterruptThread(true);
    Thread threadToStop = senderThread;
    senderThread = null;
    if (threadToStop != null) {
      try {
        threadToStop.interrupt();
        threadToStop.join(timeUnit.toMillis(timeout));
      } catch (InterruptedException ignored) {
        // that's ok
      }
    }
  }
}
