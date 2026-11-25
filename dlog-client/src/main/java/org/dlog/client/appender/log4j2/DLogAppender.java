package org.dlog.client.appender.log4j2;

import com.google.common.base.Preconditions;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.Core;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.Layout;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.config.plugins.PluginAttribute;
import org.apache.logging.log4j.core.config.plugins.PluginElement;
import org.apache.logging.log4j.core.config.plugins.PluginFactory;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.appender.api.LogEventDataAdapterFactory;
import org.dlog.client.appender.api.LogEventDataMapper;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.LogEventSenderConnectionStatus;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.netty.ExceptionUtils;

/**
 * This appender will send logs to remote server.
 *
 * <p>Make sure to initialize dependencies ASAP via publicly and statically available {@link
 * #INSTANCE}: {@link #setLogEventDataAdapterFactory(LogEventDataAdapterFactory)}, {@link
 * #setLogEventSender(LogEventSender)}, {@link #setLogEventDataMapper(LogEventDataMapper)}
 *
 * <p>Make sure to specify packages attribute in log4j2 config {@literal Configuration} element,
 * like this: {@literal packages="org.dlog.client.appender.log4j2"}
 *
 * <p>NOTE on impl: I thought of using <a
 * href="https://lmax-exchange.github.io/disruptor/user-guide/index.html">LMAX Disruptor</a> but it
 * feels like it is more complicated than we need in our scenarios. Current impl is based on
 * ConcurrentLinkedDeque which is not as performant as aforementioned Disruptor, but for our use
 * cases seem to be good enough.
 */
@Plugin(name = "DLogAppender", category = Core.CATEGORY_NAME, elementType = Appender.ELEMENT_TYPE)
public class DLogAppender extends AbstractAppender {
  /**
   * The globally accessible appender instance used by the application bootstrap to inject
   * dependencies and settings.
   *
   * <p>Log4j creates the appender through {@link #createAppender(String, Filter)}, so dependency
   * injection cannot be expressed through that factory's plugin arguments. The instance is
   * therefore published during construction and configured before {@link #enable()} is called.
   */
  public static DLogAppender INSTANCE;

  /** Adapter factory that converts Log4j events into the transport-neutral event representation. */
  public LogEventDataAdapterFactory<LogEvent> logEventDataAdapterFactory;

  /** Sender responsible for asynchronously submitting converted events to the remote service. */
  public LogEventSender logEventSender;

  /** Mapper that produces the wire event from an adapted Log4j event. */
  public LogEventDataMapper logEventDataMapper;

  /** Maximum number of events retained in memory while they await dispatch. */
  public long tooManyPendingMessagesThreshold = 20000;

  /** Delay before retrying the sender loop after a rejected or failed submission. */
  public int delayWhenSendFailedMillis = 5000;

  /** Delay before retrying the sender loop while the sender is temporarily not ready to accept. */
  public int delayWhenSenderNotReadyMillis = 100;

  /** Maximum number of queued events aggregated into one sender submission. */
  public int sendBatchSize = 256;

  /** Outcome of one attempt by the sender loop to dispatch a queued event. */
  private enum SendOutcome {
    /** Event was accepted by the sender, or there was nothing to send. */
    DISPATCHED,
    /** Sender is temporarily not ready to accept events; retry after a short delay. */
    SENDER_BUSY,
    /** Submission failed; retry after the long failure delay. */
    SEND_FAILED
  }

  /** Background thread that drains {@link #logEvents}; {@code null} when it is not running. */
  protected volatile Thread senderThread;

  /** Signals the sender loop to stop; volatile so append and lifecycle threads see it promptly. */
  protected volatile boolean isInterruptThread;

  /** Prevents the same send failure from being printed repeatedly until a send succeeds. */
  protected volatile boolean isSendFailureLogged;

  /**
   * Prevents repeated threshold warnings until the pending count falls below the threshold.
   *
   * <p>The flag is an atomic guard because every logging thread evaluates it concurrently; a plain
   * check-then-act boolean would let all of them pass the check before any of them sets it.
   */
  protected final AtomicBoolean isTooManyPendingMessagesWarnWritten = new AtomicBoolean(false);

  /**
   * Whether new events are accepted into the in-memory buffer.
   *
   * <p>Buffering starts enabled so startup events can be retained before the sender dependencies
   * and connection are ready. Disabling the appender intentionally stops accepting new events; it
   * does not attempt to guarantee delivery of events already accepted by an asynchronous sender.
   */
  protected volatile boolean isBufferingEvents = true;

  /** Monitor used to wake the sender thread when an event is appended. */
  protected final Object waiterSync = new Object();

  /** Thread-safe best-effort queue of Log4j events awaiting local submission. */
  protected ConcurrentLinkedDeque<LogEvent> logEvents = new ConcurrentLinkedDeque<>();

  /** Number of events accepted from Log4j, including events later dispatched or discarded. */
  protected AtomicLong scheduledEvents = new AtomicLong(0L);

  /** Number of events handed to the sender; this means asynchronous acceptance, not persistence. */
  protected long dispatchedEvents = 0L;

  /** Number of events removed because the local pending-event bound was exceeded. */
  protected long discardedEvents = 0L;

  /**
   * Creates the appender and publishes it for the application's later dependency injection.
   *
   * <p>The deprecated Log4j base constructor is used intentionally for compatibility with older
   * appender configurations.
   *
   * @param name appender name configured by Log4j
   * @param filter optional Log4j filter
   * @param layout optional Log4j layout; this appender maps events itself
   * @param ignoreExceptions whether Log4j should ignore exceptions raised by the appender
   */
  @SuppressWarnings("deprecation")
  protected DLogAppender(
      String name, Filter filter, Layout<? extends Serializable> layout, boolean ignoreExceptions) {
    super(name, filter, layout, ignoreExceptions);

    INSTANCE = this;
  }

  /**
   * Creates an appender from the minimal Log4j plugin configuration.
   *
   * <p>The remaining dependencies are injected through {@link #INSTANCE} before {@link #enable()}
   * is called.
   *
   * @param name configured appender name
   * @param filter optional Log4j filter
   * @return a newly constructed, initially buffering appender
   */
  @PluginFactory
  public static DLogAppender createAppender(
      @PluginAttribute("name") String name, @PluginElement("Filter") Filter filter) {
    return new DLogAppender(name, filter, null, true);
  }

  /**
   * Stops the background sender before allowing Log4j to finish stopping the appender.
   *
   * @param timeout maximum time to wait for the sender thread
   * @param timeUnit unit of {@code timeout}
   * @param changeLifeCycleState whether the superclass should change its lifecycle state
   * @return whether the superclass completed its stop operation
   */
  @Override
  protected boolean stop(long timeout, TimeUnit timeUnit, boolean changeLifeCycleState) {
    stopThread(timeout, timeUnit);
    return super.stop(timeout, timeUnit, changeLifeCycleState);
  }

  /**
   * Interrupts and joins the sender thread, if one is running.
   *
   * <p>Stopping is best effort: queued events are not synchronously drained because shutdown must
   * not block the application indefinitely on a failed network connection.
   *
   * @param timeout maximum join duration
   * @param timeUnit unit of {@code timeout}
   */
  private void stopThread(long timeout, TimeUnit timeUnit) {
    isInterruptThread = true;
    Thread threadToStop = senderThread;
    senderThread = null;
    if (threadToStop != null) {
      try {
        threadToStop.interrupt();
        threadToStop.join(timeUnit.toMillis(timeout));
      } catch (InterruptedException e) {
        // that's ok
      }
    }
  }

  /**
   * Returns the number of events not yet dispatched or discarded by this appender.
   *
   * <p>The value describes the appender's local accounting only. Events already accepted by an
   * asynchronous sender are counted as dispatched even if a later network failure loses them.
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
   * Adds a Log4j event to the local queue and wakes the sender thread.
   *
   * <p>This method intentionally performs only cheap queueing work on the logging caller's thread.
   * Conversion, network interaction, retry delays, and threshold discards happen on the sender
   * thread so application logging is not held up by network faults.
   *
   * @param event Log4j event to buffer for dispatch
   */
  @Override
  public void append(LogEvent event) {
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

  protected final Runnable logSender =
      new Runnable() {
        /** Drains the local queue until disabled or interrupted, waiting when it is empty. */
        @Override
        public void run() {
          try {
            while (!isInterruptThread) {
              while (!isInterruptThread && !logEvents.isEmpty()) {
                switch (sendBatched()) {
                  case DISPATCHED -> {}
                  case SENDER_BUSY -> waitForProgress(delayWhenSenderNotReadyMillis);
                  case SEND_FAILED -> waitForProgress(delayWhenSendFailedMillis);
                }
              }

              // now wait until more data available
              synchronized (waiterSync) {
                while (logEvents.isEmpty() && !isInterruptThread) {
                  waiterSync.wait(2000, 0);
                }
              }
            }
          } catch (InterruptedException ignored) {
            System.err.println("DLogAppender sender thread interrupted");
            // no issue
          } finally {
            senderThread = null;
          }
        }
      };

  /**
   * Attempts to submit a batch of queued events to the sender.
   *
   * <p>Up to {@link #sendBatchSize} events are drained from the queue, converted, and submitted
   * through one {@link LogEventSender#sendBatch(List)} call, so per-submission sender costs (locks,
   * validation, flushes) are amortized over the whole batch. The drained events are returned to the
   * front of the queue in their original order when conversion or submission throws. A sender may
   * reject while disconnected, unwritable, or at its in-flight limit; in those cases the caller
   * retries after a delay that depends on the reported outcome, and a readiness-aware sender can
   * cut that delay short through its {@link LogEventSenderConnectionStatus#setSenderReadyCallback}
   * notification. Once a sender accepts a batch, this appender considers its events dispatched even
   * though they may still be lost if the connection fails.
   *
   * <p>A readiness-aware sender also reports its remaining capacity through {@link
   * LogEventSenderConnectionStatus#getAvailableWriteSlots()}. When no capacity is left the appender
   * submits nothing - the events simply stay pending until the sender reports readiness again - so
   * capacity-bound senders are never deliberately pushed into their rejection path and no failure
   * message is logged for a merely full sender. When some capacity is left, the drained batch is
   * clamped to it so only events that fit are submitted in this attempt.
   *
   * @return the outcome describing which retry delay, if any, the caller should apply
   */
  private SendOutcome sendBatched() {
    int maxBatch = Math.max(1, sendBatchSize);
    if (logEventSender instanceof LogEventSenderConnectionStatus status) {
      // NOTE: Not all senders can cheaply test if connection is available
      int availableSlots = status.isCanSend() ? status.getAvailableWriteSlots() : 0;
      if (availableSlots <= 0) {
        discardEventsIfNeeded();
        return SendOutcome.SENDER_BUSY;
      }
      maxBatch = Math.min(maxBatch, availableSlots);
    }

    List<LogEvent> drained = new ArrayList<>(maxBatch);
    LogEvent next;
    while (drained.size() < maxBatch && (next = logEvents.poll()) != null) {
      drained.add(next);
    }

    if (drained.isEmpty()) {
      isTooManyPendingMessagesWarnWritten.set(false);
      return SendOutcome.DISPATCHED;
    }

    try {
      List<LogEventData> batch = new ArrayList<>(drained.size());
      for (LogEvent event : drained) {
        LogEventDataAdapter logEventDataAdapter = logEventDataAdapterFactory.createAdapter(event);
        batch.add(logEventDataMapper.map(logEventDataAdapter));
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
  private void requeueInOriginalOrder(List<LogEvent> drained) {
    for (int i = drained.size() - 1; i >= 0; i--) {
      logEvents.offerFirst(drained.get(i));
    }
  }

  /**
   * Prints one warning per series of failed submissions until a submission succeeds again.
   *
   * @param e failure raised by conversion or submission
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
   * <p>Dropping is deliberate best-effort behavior: protecting the application from unbounded
   * memory growth takes precedence over retaining every log line during a prolonged outage.
   */
  private void discardEventsIfNeeded() {
    while (getLogEventsCountPendingDispatch() > tooManyPendingMessagesThreshold) {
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
   * when a new event is appended. Interruption is treated as a stop request rather than a send
   * error, mirroring the previous sleep-based behavior.
   *
   * @param delayMillis maximum wait duration in milliseconds
   */
  protected void waitForProgress(long delayMillis) {
    try {
      synchronized (waiterSync) {
        waiterSync.wait(delayMillis);
      }
    } catch (InterruptedException ie) {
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
   * @param scheduledEventsCount current total accepted-from-Log4j count
   */
  private void displayWarningIfAny(long scheduledEventsCount) {
    long pending = scheduledEventsCount - dispatchedEvents - discardedEvents;
    if (pending >= tooManyPendingMessagesThreshold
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
   * <p>All dependencies must be injected through {@link #INSTANCE} before this method is called.
   * The preconditions prevent a background thread from repeatedly failing because configuration is
   * incomplete.
   *
   * @throws IllegalStateException if the appender is already enabled or a dependency is missing
   */
  public void enable() {
    Preconditions.checkState(senderThread == null, "Logger already enabled");
    Preconditions.checkState(
        logEventDataAdapterFactory != null,
        "logEventDataAdapterFactory must be injected before calling enable()");
    Preconditions.checkState(
        logEventSender != null, "logEventSender must be injected before calling enable()");
    Preconditions.checkState(
        logEventDataMapper != null, "logEventDataMapper must be injected before calling enable()");

    isBufferingEvents = true;
    isInterruptThread = false;

    if (logEventSender instanceof LogEventSenderConnectionStatus status) {
      // Let the sender wake the sender thread as soon as it becomes ready again instead of
      // waiting out the full busy/failure delay every time.
      status.setSenderReadyCallback(this::notifySenderReady);
    }

    senderThread = new Thread(logSender, "DLogAppender sender thread");
    senderThread.setDaemon(true);
    senderThread.start();
  }

  /**
   * Injects the factory used to adapt Log4j events.
   *
   * @param logEventDataAdapterFactory event adapter factory
   */
  public void setLogEventDataAdapterFactory(
      LogEventDataAdapterFactory<LogEvent> logEventDataAdapterFactory) {
    this.logEventDataAdapterFactory = logEventDataAdapterFactory;
  }

  /**
   * Injects the asynchronous event sender.
   *
   * @param logEventSender sender used by the background thread
   */
  public void setLogEventSender(LogEventSender logEventSender) {
    this.logEventSender = logEventSender;
  }

  /**
   * Injects the mapper that creates transport events from adapted Log4j events.
   *
   * @param logEventDataMapper event mapper
   */
  public void setLogEventDataMapper(LogEventDataMapper logEventDataMapper) {
    this.logEventDataMapper = logEventDataMapper;
  }

  /**
   * Sets the maximum number of events retained in memory while waiting for dispatch.
   *
   * <p>The bound is especially important during connection outages. Once it is exceeded, the oldest
   * queued events are discarded; a connected sender can still reject when its own outbound buffer
   * is full, so the setting is not a delivery guarantee.
   *
   * <p>Call this during configuration, before normal event production begins. The default is 20,000
   * events.
   *
   * @param tooManyPendingMessagesThreshold maximum locally retained event count
   * @throws IllegalArgumentException if the threshold is too small to provide useful buffering
   */
  public void setTooManyPendingMessagesThreshold(long tooManyPendingMessagesThreshold) {
    Preconditions.checkArgument(
        tooManyPendingMessagesThreshold > 10,
        "tooManyPendingMessagesThreshold should be greater than 10 (default 20000)");
    this.tooManyPendingMessagesThreshold = tooManyPendingMessagesThreshold;
  }

  /**
   * Sets the maximum number of queued events submitted through one {@link
   * LogEventSender#sendBatch(List)} call.
   *
   * <p>Larger batches amortize per-submission sender costs over more events but keep events in
   * flight slightly longer; smaller batches reduce that exposure. The sender still enforces its own
   * bounds and may reject a batch at any size. Call this during configuration, before normal event
   * production begins. The default is 256 events.
   *
   * @param sendBatchSize maximum events per sender submission
   * @throws IllegalArgumentException if the size is not positive
   */
  public void setSendBatchSize(int sendBatchSize) {
    Preconditions.checkArgument(sendBatchSize > 0, "sendBatchSize should be greater than 0");
    this.sendBatchSize = sendBatchSize;
  }
}
