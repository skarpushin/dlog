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
 * Sends log events to a remote DLog server. It is the Logback counterpart of the Log4j2 {@code
 * DLogAppender}, intended for applications using Spring Boot's default logging stack.
 *
 * <p>Configure it in {@code logback.xml}:
 *
 * <pre>{@code
 * <appender name="DLOG" class="org.dlog.client.appender.logback.DLogAppenderLogback"/>
 * }</pre>
 *
 * <p>The application initializes the dependencies as early as possible through the publicly
 * available {@link #INSTANCE}; the {@link org.dlog.client.config.DLogConfigLogbackMethods} helper
 * performs this wiring, and {@link org.dlog.client.appender.log4j2.DLogAppender} documents the same
 * procedure for the Log4j2 appender.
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
   * dependencies and settings; see {@link org.dlog.client.appender.log4j2.DLogAppender#INSTANCE}
   * for the shared contract.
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

  /**
   * Monitor used to wake the sender thread when an event is appended; see {@link
   * AsyncBatchingEventDispatcher#waiterSync()}.
   */
  protected final Object waiterSync = dispatcher.waiterSync();

  /** Sender loop draining the local queue; see {@link AsyncBatchingEventDispatcher#logSender()}. */
  protected final Runnable logSender = dispatcher.logSender();

  /**
   * Signals the sender loop to stop; volatile so append and lifecycle threads see it promptly. See
   * {@link AsyncBatchingEventDispatcher.Host#setInterruptThread(boolean)} for the contract, and
   * note that the dispatcher consults this field live through {@link #host()}.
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
   * <p>Stopping is best effort; see {@link AsyncBatchingEventDispatcher#stopThread(long, TimeUnit)}
   * for the exact semantics.
   */
  @Override
  public void stop() {
    dispatcher.stopThread(5, TimeUnit.SECONDS);
    super.stop();
  }

  /** {@inheritDoc} */
  @Override
  public long getLogEventsCountPendingDispatch() {
    return dispatcher.getLogEventsCountPendingDispatch();
  }

  /** {@inheritDoc} */
  @Override
  public long getDispatchedEvents() {
    return dispatcher.getDispatchedEvents();
  }

  /** {@inheritDoc} */
  @Override
  public long getDiscardedEvents() {
    return dispatcher.getDiscardedEvents();
  }

  /** {@inheritDoc} */
  @Override
  public LogEventSender logEventSender() {
    return logEventSender;
  }

  /**
   * Adds a Logback event to the local queue for dispatch; see {@link
   * AsyncBatchingEventDispatcher#append(Object)} for the threading contract.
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
   * Disables buffering and stops the sender thread; see {@link
   * AsyncBatchingEventDispatcher#disable()} for the exact behavior.
   */
  public void disable() {
    dispatcher.disable();
  }

  /**
   * Enables buffering and starts the daemon sender thread. All dependencies must be injected
   * through {@link #INSTANCE} before this method is called; see {@link
   * AsyncBatchingEventDispatcher#enable()} for the full contract.
   *
   * @throws IllegalStateException if the appender is already enabled or a dependency is missing
   */
  public void enable() {
    dispatcher.enable();
  }

  public void setLogEventDataAdapterFactory(
      LogEventDataAdapterFactory<ILoggingEvent> logEventDataAdapterFactory) {
    this.logEventDataAdapterFactory = logEventDataAdapterFactory;
  }

  public void setLogEventSender(LogEventSender logEventSender) {
    this.logEventSender = logEventSender;
  }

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
   * <p>The application calls this during configuration, before normal event production begins. The
   * default is 20,000 events.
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
   * bounds and may reject a batch at any size. The application calls this during configuration,
   * before normal event production begins. The default is 256 events.
   *
   * @param sendBatchSize maximum events per sender submission
   * @throws IllegalArgumentException if the size is not positive
   */
  public void setSendBatchSize(int sendBatchSize) {
    Preconditions.checkArgument(sendBatchSize > 0, "sendBatchSize should be greater than 0");
    this.sendBatchSize = sendBatchSize;
  }

  /**
   * Bridges the dispatcher to this appender's public configuration fields; see {@link
   * AsyncBatchingEventDispatcher.Host} for the live-accessor contract.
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
