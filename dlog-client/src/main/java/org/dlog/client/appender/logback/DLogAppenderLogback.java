package org.dlog.client.appender.logback;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import com.google.common.base.Preconditions;
import java.util.concurrent.TimeUnit;
import org.dlog.client.appender.api.LogEventBufferMetrics;
import org.dlog.client.appender.api.LogEventDataAdapterFactory;
import org.dlog.client.appender.api.LogEventDataMapper;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.core.AsyncBatchingEventDispatcher;

/**
 * This appender will send logs to remote server. It is the Logback counterpart of the Log4j2 {@code
 * DLogAppender}, intended for applications using Spring Boot's default logging stack.
 *
 * <p>Configure it in {@code logback.xml}:
 *
 * <pre>{@code
 * <appender name="DLOG" class="org.dlog.client.appender.logback.DLogAppenderLogback"/>
 * }</pre>
 *
 * <p>Make sure to initialize dependencies ASAP via publicly and statically available {@link
 * #INSTANCE}: {@link #setLogEventDataAdapterFactory(LogEventDataAdapterFactory)}, {@link
 * #setLogEventSender(LogEventSender)}, {@link #setLogEventDataMapper(LogEventDataMapper)}. The
 * {@link org.dlog.client.config.DLogConfigLogbackMethods} helper performs this wiring.
 *
 * <p>Logback instantiates the appender through reflective {@code start()}/{@code stop()} lifecycle
 * calls, so dependency injection cannot be expressed through configuration; the instance is
 * published during construction, and {@code start()} only marks the appender as ready to buffer.
 * The daemon sender thread starts later, when {@link #enable()} is invoked by the application
 * bootstrap after all dependencies are injected.
 *
 * <p>The queueing, batching and sending machinery lives in the framework-neutral {@link
 * AsyncBatchingEventDispatcher}, shared with the Log4j2 appender.
 */
public class DLogAppenderLogback extends UnsynchronizedAppenderBase<ILoggingEvent>
    implements LogEventBufferMetrics {
  /**
   * The globally accessible appender instance used by the application bootstrap to inject
   * dependencies and settings.
   *
   * <p>Logback creates the appender through {@code logback.xml}, so dependency injection cannot be
   * expressed through configuration. The instance is therefore published during construction and
   * configured before {@link #enable()} is called.
   */
  public static DLogAppenderLogback INSTANCE;

  /** Adapter factory that converts Logback events into the transport-neutral representation. */
  public LogEventDataAdapterFactory<ILoggingEvent> logEventDataAdapterFactory;

  /** Sender responsible for asynchronously submitting converted events to the remote service. */
  public LogEventSender logEventSender;

  /** Mapper that produces the wire event from an adapted Logback event. */
  public LogEventDataMapper logEventDataMapper;

  /** Maximum number of events retained in memory while they await dispatch. */
  public long tooManyPendingMessagesThreshold = 20000;

  /** Delay before retrying the sender loop after a rejected or failed submission. */
  public int delayWhenSendFailedMillis = 5000;

  /** Delay before retrying the sender loop while the sender is temporarily not ready to accept. */
  public int delayWhenSenderNotReadyMillis = 100;

  /** Maximum number of queued events aggregated into one sender submission. */
  public int sendBatchSize = 256;

  private final AsyncBatchingEventDispatcher<ILoggingEvent> dispatcher =
      new AsyncBatchingEventDispatcher<>(host());

  /** Monitor used to wake the sender thread when an event is appended. */
  protected final Object waiterSync = dispatcher.waiterSync();

  /** Sender loop draining the local queue; runnable so tests can drive it manually. */
  protected final Runnable logSender = dispatcher.logSender();

  /**
   * Signals the sender loop to stop; volatile so append and lifecycle threads see it promptly. The
   * dispatcher consults this field live through {@link #host()}.
   */
  protected volatile boolean isInterruptThread;

  /** Creates the appender and publishes it for the application's later dependency injection. */
  public DLogAppenderLogback() {
    INSTANCE = this;
  }

  /**
   * Marks the appender as ready to buffer events.
   *
   * <p>Logback calls this during configuration initialization, which happens before the Spring
   * context injects dependencies. Buffering is enabled from the start, so early startup events are
   * retained and dispatched once {@link #enable()} starts the sender thread.
   */
  @Override
  public void start() {
    super.start();
  }

  /**
   * Stops the background sender before allowing Logback to finish stopping the appender.
   *
   * <p>Stopping is best effort: queued events are not synchronously drained because shutdown must
   * not block the application indefinitely on a failed network connection.
   */
  @Override
  public void stop() {
    dispatcher.stopThread(5, TimeUnit.SECONDS);
    super.stop();
  }

  /**
   * Returns the number of events not yet dispatched or discarded by this appender.
   *
   * <p>The value describes the appender's local accounting only. Events already accepted by an
   * asynchronous sender are counted as dispatched even if a later network failure loses them.
   *
   * @return current locally pending event count
   */
  @Override
  public long getLogEventsCountPendingDispatch() {
    return dispatcher.getLogEventsCountPendingDispatch();
  }

  /**
   * Returns the number of events accepted by the configured sender.
   *
   * <p>This is not a server receipt or persistence acknowledgement because {@link LogEventSender}
   * is asynchronous.
   *
   * @return cumulative locally dispatched count
   */
  @Override
  public long getDispatchedEvents() {
    return dispatcher.getDispatchedEvents();
  }

  /**
   * Returns the number of events discarded after the local memory threshold was exceeded.
   *
   * @return cumulative discarded count since the last disable/reset
   */
  @Override
  public long getDiscardedEvents() {
    return dispatcher.getDiscardedEvents();
  }

  /**
   * @return the currently injected sender, for {@link LogEventBufferMetrics} reporting
   */
  @Override
  public LogEventSender logEventSender() {
    return logEventSender;
  }

  /**
   * Adds a Logback event to the local queue and wakes the sender thread.
   *
   * <p>This method intentionally performs only cheap queueing work on the logging caller's thread.
   * Conversion, network interaction, retry delays, and threshold discards happen on the sender
   * thread so application logging is not held up by network faults.
   *
   * <p>NOTE: Logback resolves the MDC lazily, on whichever thread asks first. Because this appender
   * dispatches asynchronously, {@link ILoggingEvent#prepareForDeferredProcessing()} is called here,
   * on the logging thread, so the sender thread sees the MDC of the call site instead of its own
   * (empty) one. For events whose snapshot is already taken this is a no-op.
   *
   * @param event Logback event to buffer for dispatch
   */
  @Override
  protected void append(ILoggingEvent event) {
    event.prepareForDeferredProcessing();
    dispatcher.append(event);
  }

  /**
   * Disables buffering, stops the sender thread, resets counters, and clears queued events.
   *
   * <p>This operation is intentionally lossy for events still held locally. It is intended for
   * lifecycle reconfiguration, where promptly releasing the appender's resources is more useful
   * than waiting for a possibly unavailable remote server.
   */
  public void disable() {
    dispatcher.disable();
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
    dispatcher.enable();
  }

  /**
   * Injects the factory used to adapt Logback events.
   *
   * @param logEventDataAdapterFactory event adapter factory
   */
  public void setLogEventDataAdapterFactory(
      LogEventDataAdapterFactory<ILoggingEvent> logEventDataAdapterFactory) {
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
   * Injects the mapper that creates transport events from adapted Logback events.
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
   * LogEventSender#sendBatch(java.util.List)} call.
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

  /**
   * Bridges the dispatcher to this appender's public configuration fields. Every accessor is read
   * live so dependencies and settings replaced mid-run take effect on the next loop iteration.
   *
   * @return the host view of this appender
   */
  private AsyncBatchingEventDispatcher.Host<ILoggingEvent> host() {
    return new AsyncBatchingEventDispatcher.Host<>() {
      @Override
      public LogEventDataAdapterFactory<ILoggingEvent> logEventDataAdapterFactory() {
        return DLogAppenderLogback.this.logEventDataAdapterFactory;
      }

      @Override
      public LogEventSender logEventSender() {
        return DLogAppenderLogback.this.logEventSender;
      }

      @Override
      public LogEventDataMapper logEventDataMapper() {
        return DLogAppenderLogback.this.logEventDataMapper;
      }

      @Override
      public long tooManyPendingMessagesThreshold() {
        return DLogAppenderLogback.this.tooManyPendingMessagesThreshold;
      }

      @Override
      public int delayWhenSendFailedMillis() {
        return DLogAppenderLogback.this.delayWhenSendFailedMillis;
      }

      @Override
      public int delayWhenSenderNotReadyMillis() {
        return DLogAppenderLogback.this.delayWhenSenderNotReadyMillis;
      }

      @Override
      public int sendBatchSize() {
        return DLogAppenderLogback.this.sendBatchSize;
      }

      @Override
      public boolean isInterruptThread() {
        return DLogAppenderLogback.this.isInterruptThread;
      }

      @Override
      public void setInterruptThread(boolean isInterruptThread) {
        DLogAppenderLogback.this.isInterruptThread = isInterruptThread;
      }

      @Override
      public String senderThreadName() {
        return "DLogAppenderLogback sender thread";
      }
    };
  }
}
