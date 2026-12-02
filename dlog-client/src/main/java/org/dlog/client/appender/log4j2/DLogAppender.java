package org.dlog.client.appender.log4j2;

import com.google.common.base.Preconditions;
import java.io.Serializable;
import java.util.concurrent.TimeUnit;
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
import org.dlog.client.appender.api.LogEventBufferMetrics;
import org.dlog.client.appender.api.LogEventDataAdapterFactory;
import org.dlog.client.appender.api.LogEventDataMapper;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.core.AsyncBatchingEventDispatcher;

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
 * <p>The queueing, batching and sending machinery lives in the framework-neutral {@link
 * AsyncBatchingEventDispatcher}, shared with the Logback appender; this class only adapts the
 * Log4j2 lifecycle to it.
 */
@Plugin(name = "DLogAppender", category = Core.CATEGORY_NAME, elementType = Appender.ELEMENT_TYPE)
public class DLogAppender extends AbstractAppender implements LogEventBufferMetrics {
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

  private final AsyncBatchingEventDispatcher<LogEvent> dispatcher =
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
    dispatcher.stopThread(timeout, timeUnit);
    return super.stop(timeout, timeUnit, changeLifeCycleState);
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
  private AsyncBatchingEventDispatcher.Host<LogEvent> host() {
    return new AsyncBatchingEventDispatcher.Host<>() {
      @Override
      public LogEventDataAdapterFactory<LogEvent> logEventDataAdapterFactory() {
        return DLogAppender.this.logEventDataAdapterFactory;
      }

      @Override
      public LogEventSender logEventSender() {
        return DLogAppender.this.logEventSender;
      }

      @Override
      public LogEventDataMapper logEventDataMapper() {
        return DLogAppender.this.logEventDataMapper;
      }

      @Override
      public long tooManyPendingMessagesThreshold() {
        return DLogAppender.this.tooManyPendingMessagesThreshold;
      }

      @Override
      public int delayWhenSendFailedMillis() {
        return DLogAppender.this.delayWhenSendFailedMillis;
      }

      @Override
      public int delayWhenSenderNotReadyMillis() {
        return DLogAppender.this.delayWhenSenderNotReadyMillis;
      }

      @Override
      public int sendBatchSize() {
        return DLogAppender.this.sendBatchSize;
      }

      @Override
      public boolean isInterruptThread() {
        return DLogAppender.this.isInterruptThread;
      }

      @Override
      public void setInterruptThread(boolean isInterruptThread) {
        DLogAppender.this.isInterruptThread = isInterruptThread;
      }

      @Override
      public String senderThreadName() {
        return "DLogAppender sender thread";
      }
    };
  }
}
