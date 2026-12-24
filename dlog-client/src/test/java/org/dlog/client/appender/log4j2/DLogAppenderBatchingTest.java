package org.dlog.client.appender.log4j2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.message.SimpleMessage;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.LogEventSenderConnectionStatus;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.junit.jupiter.api.Test;

/**
 * Verifies the batched dispatch behavior of the sender loop: one sender submission per drain,
 * ordered requeue of a failed batch, and early wakeup through the sender readiness callback.
 */
class DLogAppenderBatchingTest {

  @Test
  void drainsQueueIntoOneSendBatchCallAndCountsAllEvents() throws Exception {
    RecordingBatchSender sender = new RecordingBatchSender();
    DLogAppender appender = newAppender(sender);
    for (int i = 0; i < 10; i++) {
      appender.append(newEvent("m" + i));
    }

    Thread loop = new Thread(appender.logSender, "test-sender-loop");
    loop.start();
    waitUntil(() -> appender.getDispatchedEvents() == 10);
    stopLoop(appender, loop);

    assertEquals(1, sender.batches.size(), "one drain should produce exactly one sendBatch call");
    assertEquals(
        List.of("m0", "m1", "m2", "m3", "m4", "m5", "m6", "m7", "m8", "m9"), sender.batches.get(0));
    assertEquals(10, appender.getDispatchedEvents());
    assertEquals(0, appender.getLogEventsCountPendingDispatch());
  }

  @Test
  void failedBatchIsRequeuedInOriginalOrderAndRetried() throws Exception {
    RecordingBatchSender failingSender =
        new RecordingBatchSender(new RuntimeException("Send failed"));
    DLogAppender appender = newAppender(failingSender);
    appender.delayWhenSendFailedMillis = 20;
    appender.append(newEvent("m0"));
    appender.append(newEvent("m1"));
    appender.append(newEvent("m2"));

    ByteArrayOutputStream stderr = redirectStderr();
    Thread loop = new Thread(appender.logSender, "test-sender-loop");
    loop.start();
    waitUntil(
        () -> stderr.toString(StandardCharsets.UTF_8).contains("Sending logs to remote storage"));
    // While the first sender keeps failing, nothing may count as dispatched
    assertEquals(0, appender.getDispatchedEvents());
    assertEquals(3, appender.getLogEventsCountPendingDispatch()); // re-queued, not lost

    // A working sender is injected mid-run; the loop must drain the re-queued batch in order
    RecordingBatchSender workingSender = new RecordingBatchSender();
    appender.logEventSender = workingSender;
    waitUntil(() -> appender.getDispatchedEvents() == 3);
    stopLoop(appender, loop);

    assertEquals(
        List.of("m0", "m1", "m2"), workingSender.batches.get(0), "requeue must preserve order");
    String logged = stderr.toString(StandardCharsets.UTF_8);
    assertEquals(1, countOccurrences(logged, "Sending logs to remote storage failed."));
  }

  @Test
  void readinessCallbackWakesTheWaitingSenderLoop() throws Exception {
    CallbackSender sender = new CallbackSender();
    DLogAppender appender = newAppender(sender);
    appender.delayWhenSenderNotReadyMillis = 60_000;
    appender.append(newEvent("m0"));

    appender.enable();
    long dispatchedWhileEnabled;
    try {
      // The sender must be registered for readiness notifications on enable()
      waitUntil(() -> sender.readyCallback.get() != null);
      assertEquals(0, appender.getDispatchedEvents());

      // Sender becomes ready long before the 60s busy delay expires. Real senders fire the
      // callback on every readiness transition (writability, auth confirmation, write
      // completion), so the test signals repeatedly until progress is visible - this also
      // covers the benign race where the signal arrives just before the loop starts waiting.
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

  private static DLogAppender newAppender(LogEventSender sender) {
    DLogAppender appender = new DLogAppender("test", null, null, true);
    appender.logEventDataAdapterFactory = MessagedDataAdapter::new;
    appender.logEventDataMapper =
        data -> {
          LogEventData ret = new LogEventData();
          ret.setMessage(data.getMessage());
          return ret;
        };
    appender.logEventSender = sender;
    return appender;
  }

  /**
   * Records the messages of every batch handed to {@link LogEventSender#sendBatch(List)}. The
   * single-event {@link LogEventSender#send(LogEventData)} throws, which proves that the appender
   * submits one batch instead of N single events.
   */
  private static final class RecordingBatchSender implements LogEventSender {
    final List<List<String>> batches = new ArrayList<>();
    private final RuntimeException failure;

    RecordingBatchSender() {
      this(null);
    }

    RecordingBatchSender(RuntimeException failure) {
      this.failure = failure;
    }

    @Override
    public void sendBatch(List<LogEventData> batch) {
      if (failure != null) {
        throw failure;
      }
      List<String> messages = new ArrayList<>();
      for (LogEventData logEventData : batch) {
        messages.add(logEventData.getMessage());
      }
      synchronized (batches) {
        batches.add(messages);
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

  /** Exposes the Log4j event's formatted message so that assertions can check the event order. */
  private static final class MessagedDataAdapter implements LogEventDataAdapter {
    private final String message;

    MessagedDataAdapter(LogEvent event) {
      this.message = event.getMessage().getFormattedMessage();
    }

    @Override
    public long getTimeStamp() {
      return 0L;
    }

    @Override
    public String getSeverity() {
      return "INFO";
    }

    @Override
    public String getTraceId() {
      return null;
    }

    @Override
    public String getSpanId() {
      return null;
    }

    @Override
    public String getParentSpanId() {
      return null;
    }

    @Override
    public String getThread() {
      return null;
    }

    @Override
    public String getLoggerName() {
      return null;
    }

    @Override
    public String getAction() {
      return null;
    }

    @Override
    public String getUser() {
      return null;
    }

    @Override
    public String getIp() {
      return null;
    }

    @Override
    public String getTenantId() {
      return null;
    }

    @Override
    public String getMessage() {
      return message;
    }

    @Override
    public ExceptionDescription[] getExceptionsChain() {
      return new ExceptionDescription[0];
    }
  }

  private static LogEvent newEvent(String message) {
    return Log4jLogEvent.newBuilder().setMessage(new SimpleMessage(message)).build();
  }

  private static ByteArrayOutputStream redirectStderr() {
    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    System.setErr(new PrintStream(buffer, true, StandardCharsets.UTF_8));
    return buffer;
  }

  private static void stopLoop(DLogAppender appender, Thread loopThread) {
    appender.isInterruptThread = true;
    synchronized (appender.waiterSync) {
      appender.waiterSync.notifyAll();
    }
    loopThread.interrupt();
    try {
      loopThread.join(5000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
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

  private static int countOccurrences(String text, String needle) {
    int count = 0;
    int index = 0;
    while ((index = text.indexOf(needle, index)) != -1) {
      count++;
      index += needle.length();
    }
    return count;
  }
}
