package org.dlog.client.appender.logback;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.LogEventSenderConnectionStatus;
import org.dlog.client.code.api.DLogContextKeys;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Verifies the Logback appender end to end: buffering before dependencies are injected and {@code
 * enable()} is called, full dispatch of an event logged through a real {@link LoggerContext}
 * (including MDC context and exception chain), and the disable/stop lifecycle.
 */
class DLogAppenderLogbackTest {

  @AfterEach
  void resetInstance() {
    DLogAppenderLogback.INSTANCE = null;
  }

  @Test
  void buffersEventsBeforeEnableAndDispatchesOnceEnabled() throws Exception {
    RecordingBatchSender sender = new RecordingBatchSender();
    DLogAppenderLogback appender = newAppender(sender);
    for (int i = 0; i < 5; i++) {
      appender.append(newEvent("m" + i));
    }

    // No sender thread yet: everything stays buffered, nothing counts as dispatched
    assertEquals(5, appender.getLogEventsCountPendingDispatch());
    assertEquals(0, appender.getDispatchedEvents());

    appender.enable();
    try {
      waitUntil(() -> appender.getDispatchedEvents() == 5);
    } finally {
      appender.disable();
    }

    assertEquals(
        List.of("m0", "m1", "m2", "m3", "m4"), sender.messages(), "one ordered batch expected");
    assertEquals(0, appender.getLogEventsCountPendingDispatch());
  }

  @Test
  void loggingThroughRealLoggerContextCapturesMdcAndExceptionChain() throws Exception {
    RecordingBatchSender sender = new RecordingBatchSender();
    DLogAppenderLogback appender = newAppender(sender);
    appender.setName("DLOG-TEST");

    LoggerContext context = newLoggerContext();
    appender.setContext(context);
    appender.start();
    Logger logger = context.getLogger("com.example.Service");
    logger.addAppender(appender);
    logger.setLevel(Level.DEBUG);
    logger.setAdditive(false);

    context.getMDCAdapter().put(DLogContextKeys.DLOG_TRACE_ID, "trace-1");
    context.getMDCAdapter().put(DLogContextKeys.DLOG_SPAN_ID, "span-1");
    context.getMDCAdapter().put(DLogContextKeys.DLOG_PARENT_SPAN_ID, "parent-1");
    context.getMDCAdapter().put(DLogContextKeys.DLOG_ACTION, "DoThing");
    context.getMDCAdapter().put(DLogContextKeys.DLOG_USER, "alice");
    context.getMDCAdapter().put(DLogContextKeys.DLOG_IP, "10.0.0.1");

    appender.enable();
    try {
      logger.error("boom {}", "arg", new IllegalStateException("root cause"));
      waitUntil(() -> appender.getDispatchedEvents() == 1);

      LogEventData event = sender.events.get(0);
      assertEquals("boom arg", event.getMessage());
      assertEquals("ERROR", event.getSeverity());
      assertEquals("com.example.Service", event.getLoggerName());
      assertEquals(Thread.currentThread().getName(), event.getThread());
      assertEquals("trace-1", event.getTraceId());
      assertEquals("span-1", event.getSpanId());
      assertEquals("parent-1", event.getParentSpanId());
      assertEquals("DoThing", event.getAction());
      assertEquals("alice", event.getUser());
      assertEquals("10.0.0.1", event.getIp());
      assertTrue(event.getTimeStamp() > 0);

      assertEquals(1, event.getExceptionsChain().length);
      assertEquals(
          IllegalStateException.class.getName(), event.getExceptionsChain()[0].getExceptionClass());
      assertEquals("root cause", event.getExceptionsChain()[0].getMessage());
      assertTrue(event.getExceptionsChain()[0].getStackTrace().length > 0);
    } finally {
      for (String key :
          List.of(
              DLogContextKeys.DLOG_TRACE_ID,
              DLogContextKeys.DLOG_SPAN_ID,
              DLogContextKeys.DLOG_PARENT_SPAN_ID,
              DLogContextKeys.DLOG_ACTION,
              DLogContextKeys.DLOG_USER,
              DLogContextKeys.DLOG_IP)) {
        context.getMDCAdapter().remove(key);
      }
      appender.disable();
      appender.stop();
    }
  }

  @Test
  void disableStopsBufferingAndResetsCounters() throws Exception {
    RecordingBatchSender sender = new RecordingBatchSender();
    DLogAppenderLogback appender = newAppender(sender);
    appender.append(newEvent("m0"));

    appender.enable();
    waitUntil(() -> appender.getDispatchedEvents() == 1);
    appender.disable();

    assertEquals(0, appender.getDispatchedEvents(), "disable() must reset counters");
    appender.append(newEvent("after-disable"));
    assertEquals(0, appender.getLogEventsCountPendingDispatch(), "buffering must stay off");
  }

  @Test
  void readinessCallbackIsRegisteredOnEnableAndClearedOnDisable() throws Exception {
    CallbackSender sender = new CallbackSender();
    DLogAppenderLogback appender = newAppender(sender);
    appender.delayWhenSenderNotReadyMillis = 60_000;
    appender.append(newEvent("m0"));

    appender.enable();
    long dispatchedWhileEnabled;
    try {
      waitUntil(() -> sender.readyCallback.get() != null);
      assertEquals(0, appender.getDispatchedEvents());

      sender.canSend.set(true);
      waitUntil(() -> appender.getDispatchedEvents() == 1, () -> sender.readyCallback.get().run());
      // NOTE: snapshot before disable(): it resets the counters
      dispatchedWhileEnabled = appender.getDispatchedEvents();
    } finally {
      appender.disable();
    }

    assertEquals(1, dispatchedWhileEnabled);
    assertNull(sender.readyCallback.get(), "disable() must clear the readiness callback");
  }

  @Test
  void logbackStopStopsTheSenderThread() throws Exception {
    RecordingBatchSender sender = new RecordingBatchSender();
    DLogAppenderLogback appender = newAppender(sender);
    appender.enable();
    String senderThreadName = "DLogAppenderLogback sender thread";
    waitUntil(() -> threadNamed(senderThreadName) != null);

    appender.stop();
    waitUntil(() -> threadNamed(senderThreadName) == null);
    assertTrue(appender.getLogEventsCountPendingDispatch() >= 0, "appender still queryable");
  }

  /**
   * Creates a context with the MDC adapter Logback's SLF4J provider would normally install: bare
   * {@code new LoggerContext()} instances have none, which breaks lazy MDC snapshotting.
   */
  private static LoggerContext newLoggerContext() {
    LoggerContext context = new LoggerContext();
    context.setMDCAdapter(new LogbackMDCAdapter());
    return context;
  }

  private static Thread threadNamed(String name) {
    for (Thread thread : Thread.getAllStackTraces().keySet()) {
      if (name.equals(thread.getName())) {
        return thread;
      }
    }
    return null;
  }

  private static DLogAppenderLogback newAppender(LogEventSender sender) {
    DLogAppenderLogback appender = new DLogAppenderLogback();
    appender.logEventDataAdapterFactory = MessagedDataAdapter::new;
    appender.logEventDataMapper =
        data -> {
          LogEventData ret = new LogEventData();
          ret.setMessage(data.getMessage());
          ret.setSeverity(data.getSeverity());
          ret.setTimeStamp(data.getTimeStamp());
          ret.setThread(data.getThread());
          ret.setLoggerName(data.getLoggerName());
          ret.setTraceId(data.getTraceId());
          ret.setSpanId(data.getSpanId());
          ret.setParentSpanId(data.getParentSpanId());
          ret.setAction(data.getAction());
          ret.setUser(data.getUser());
          ret.setIp(data.getIp());
          ret.setExceptionsChain(data.getExceptionsChain());
          return ret;
        };
    appender.logEventSender = sender;
    return appender;
  }

  private static ILoggingEvent newEvent(String message) {
    LoggerContext context = newLoggerContext();
    return new LoggingEvent(
        DLogAppenderLogbackTest.class.getName(),
        context.getLogger("com.example.Test"),
        Level.INFO,
        message,
        null,
        null);
  }

  private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.currentTimeMillis() + 10_000;
    while (!condition.getAsBoolean()) {
      if (System.currentTimeMillis() > deadline) {
        throw new AssertionError("condition not met within timeout");
      }
      Thread.sleep(10);
    }
  }

  /**
   * Behaves like {@link #waitUntil(BooleanSupplier)} and re-fires {@code signal} between checks.
   */
  private static void waitUntil(BooleanSupplier condition, Runnable signalBetweenChecks)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + 10_000;
    while (!condition.getAsBoolean()) {
      signalBetweenChecks.run();
      if (System.currentTimeMillis() > deadline) {
        throw new AssertionError("condition not met within timeout");
      }
      Thread.sleep(10);
    }
  }

  /** Records every event handed to {@link LogEventSender#sendBatch(List)}. */
  private static final class RecordingBatchSender implements LogEventSender {
    final List<LogEventData> events = new ArrayList<>();

    List<String> messages() {
      List<String> ret = new ArrayList<>();
      for (LogEventData event : events) {
        ret.add(event.getMessage());
      }
      return ret;
    }

    @Override
    public void sendBatch(List<LogEventData> batch) {
      synchronized (events) {
        events.addAll(batch);
      }
    }

    @Override
    public void send(LogEventData logEventData) {
      throw new AssertionError("single-event send() must not be used for batched dispatch");
    }
  }

  /** Becomes ready only after the test triggers its readiness callback. */
  private static final class CallbackSender
      implements LogEventSender, LogEventSenderConnectionStatus {
    final AtomicReference<Runnable> readyCallback = new AtomicReference<>();
    final AtomicBoolean canSend = new AtomicBoolean(false);

    @Override
    public boolean isCanSend() {
      return canSend.get();
    }

    @Override
    public int getAvailableWriteSlots() {
      return Integer.MAX_VALUE;
    }

    @Override
    public void setSenderReadyCallback(Runnable callback) {
      readyCallback.set(callback);
    }

    @Override
    public void send(LogEventData logEventData) {
      // batched dispatch goes through sendBatch(List); nothing to record here
    }

    @Override
    public void sendBatch(List<LogEventData> batch) {
      for (LogEventData logEventData : batch) {
        send(logEventData);
      }
    }
  }

  /** Exposes the Logback event's fields so that assertions can check them. */
  private static final class MessagedDataAdapter implements LogEventDataAdapter {
    private final ILoggingEvent event;

    MessagedDataAdapter(ILoggingEvent event) {
      this.event = event;
    }

    @Override
    public long getTimeStamp() {
      return event.getTimeStamp();
    }

    @Override
    public String getSeverity() {
      return event.getLevel().toString();
    }

    @Override
    public String getTraceId() {
      return event.getMDCPropertyMap().get(DLogContextKeys.DLOG_TRACE_ID);
    }

    @Override
    public String getSpanId() {
      return event.getMDCPropertyMap().get(DLogContextKeys.DLOG_SPAN_ID);
    }

    @Override
    public String getParentSpanId() {
      return event.getMDCPropertyMap().get(DLogContextKeys.DLOG_PARENT_SPAN_ID);
    }

    @Override
    public String getThread() {
      return event.getThreadName();
    }

    @Override
    public String getLoggerName() {
      return event.getLoggerName();
    }

    @Override
    public String getAction() {
      return event.getMDCPropertyMap().get(DLogContextKeys.DLOG_ACTION);
    }

    @Override
    public String getUser() {
      return event.getMDCPropertyMap().get(DLogContextKeys.DLOG_USER);
    }

    @Override
    public String getIp() {
      return event.getMDCPropertyMap().get(DLogContextKeys.DLOG_IP);
    }

    @Override
    public String getTenantId() {
      return event.getMDCPropertyMap().get(DLogContextKeys.DLOG_TENANT_ID);
    }

    @Override
    public String getMessage() {
      return event.getFormattedMessage();
    }

    @Override
    public ExceptionDescription[] getExceptionsChain() {
      return new LogEventDataAdapterLogbackImpl(event).getExceptionsChain();
    }
  }
}
