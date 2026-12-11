package org.dlog.client.appender.log4j2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.LogEventSenderConnectionStatus;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.junit.jupiter.api.Test;

class DLogAppenderSenderLoopTest {

  @Test
  void busySenderRetriesSoonAndDrainsQueueWithoutFailureLog() throws Exception {
    BusyThenReadySender sender = new BusyThenReadySender(3);
    DLogAppender appender = newAppender(sender);
    appender.delayWhenSenderNotReadyMillis = 1;
    for (int i = 0; i < 5; i++) {
      appender.append(newEvent());
    }

    ByteArrayOutputStream stderr = redirectStderr();
    try {
      Thread loop = new Thread(appender.logSender, "test-sender-loop");
      loop.start();
      waitUntil(() -> sender.acceptedCount.get() == 5);
      stopLoop(appender, loop);
    } finally {
      System.setErr(System.err);
    }

    assertEquals(5, appender.getDispatchedEvents());
    assertEquals(0, appender.getLogEventsCountPendingDispatch());
    assertTrue(stderr.toString(StandardCharsets.UTF_8).isBlank());
  }

  @Test
  void sendFailureLogsFullCauseChainOnce() throws Exception {
    RuntimeException failure =
        new RuntimeException(
            "Send failed",
            new IllegalStateException("Cannot send, too many writes are outstanding"));
    ThrowingSender sender = new ThrowingSender(failure);
    DLogAppender appender = newAppender(sender);
    appender.append(newEvent());

    ByteArrayOutputStream stderr = redirectStderr();
    try {
      Thread loop = new Thread(appender.logSender, "test-sender-loop");
      loop.start();
      waitUntil(
          () ->
              stderr
                  .toString(StandardCharsets.UTF_8)
                  .contains("Cannot send, too many writes are outstanding"));
      stopLoop(appender, loop);
    } finally {
      System.setErr(System.err);
    }

    String logged = stderr.toString(StandardCharsets.UTF_8);
    assertTrue(logged.contains("Sending logs to remote storage failed."));
    assertTrue(logged.contains("RuntimeException (Send failed)"));
    assertTrue(
        logged.contains("IllegalStateException (Cannot send, too many writes are outstanding)"));
    assertEquals(1, countOccurrences(logged, "Sending logs to remote storage failed."));
    assertEquals(1, appender.getLogEventsCountPendingDispatch()); // event was re-queued, not lost
  }

  @Test
  void capacityLimitedSenderDrainsOnlyWhatFitsWithoutFailureLog() throws Exception {
    LimitedCapacitySender sender = new LimitedCapacitySender(2);
    DLogAppender appender = newAppender(sender);
    appender.delayWhenSenderNotReadyMillis = 1;
    for (int i = 0; i < 10; i++) {
      appender.append(newEvent());
    }

    ByteArrayOutputStream stderr = redirectStderr();
    try {
      Thread loop = new Thread(appender.logSender, "test-sender-loop");
      loop.start();
      waitUntil(() -> sender.acceptedCount.get() == 2);
      stopLoop(appender, loop);

      assertEquals(2, sender.batchSizes.get(0), "first batch must be clamped to free capacity");
      assertEquals(8, appender.getLogEventsCountPendingDispatch());
      assertTrue(stderr.toString(StandardCharsets.UTF_8).isBlank());

      sender.availableSlots.addAndGet(8);
      appender.isInterruptThread = false;
      Thread resumedLoop = new Thread(appender.logSender, "test-sender-loop-resumed");
      resumedLoop.start();
      waitUntil(() -> sender.acceptedCount.get() == 10);
      stopLoop(appender, resumedLoop);
    } finally {
      System.setErr(System.err);
    }

    assertEquals(10, appender.getDispatchedEvents());
    assertEquals(0, appender.getLogEventsCountPendingDispatch());
    assertTrue(stderr.toString(StandardCharsets.UTF_8).isBlank());
  }

  private static DLogAppender newAppender(LogEventSender sender) {
    DLogAppender appender = new DLogAppender("test", null, null, true);
    appender.logEventDataAdapterFactory = event -> new StubDataAdapter();
    appender.logEventDataMapper = data -> new LogEventData();
    appender.logEventSender = sender;
    return appender;
  }

  private static LogEvent newEvent() {
    return Log4jLogEvent.newBuilder().build();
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

  private static int countOccurrences(String text, String needle) {
    int count = 0;
    int index = 0;
    while ((index = text.indexOf(needle, index)) != -1) {
      count++;
      index += needle.length();
    }
    return count;
  }

  private static final class BusyThenReadySender
      implements LogEventSender, LogEventSenderConnectionStatus {
    private final AtomicInteger busyChecksLeft;
    private final AtomicInteger acceptedCount = new AtomicInteger();

    BusyThenReadySender(int busyChecks) {
      this.busyChecksLeft = new AtomicInteger(busyChecks);
    }

    @Override
    public boolean isCanSend() {
      return busyChecksLeft.getAndUpdate(count -> Math.max(0, count - 1)) <= 0;
    }

    @Override
    public void send(LogEventData logEventData) {
      acceptedCount.incrementAndGet();
    }
  }

  private record ThrowingSender(RuntimeException failure) implements LogEventSender {
    @Override
    public void send(LogEventData logEventData) {
      throw failure;
    }
  }

  /** Status sender with an explicit slot budget: every accepted event consumes one slot. */
  private static final class LimitedCapacitySender
      implements LogEventSender, LogEventSenderConnectionStatus {
    private final AtomicInteger availableSlots;
    private final AtomicInteger acceptedCount = new AtomicInteger();
    private final List<Integer> batchSizes = new ArrayList<>();

    LimitedCapacitySender(int initialSlots) {
      this.availableSlots = new AtomicInteger(initialSlots);
    }

    @Override
    public boolean isCanSend() {
      return availableSlots.get() > 0;
    }

    @Override
    public int getAvailableWriteSlots() {
      return availableSlots.get();
    }

    @Override
    public void send(LogEventData logEventData) {
      availableSlots.decrementAndGet();
      acceptedCount.incrementAndGet();
    }

    @Override
    public void sendBatch(List<LogEventData> batch) {
      batchSizes.add(batch.size());
      LogEventSender.super.sendBatch(batch);
    }
  }

  private static final class StubDataAdapter implements LogEventDataAdapter {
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
      return null;
    }

    @Override
    public ExceptionDescription[] getExceptionsChain() {
      return new ExceptionDescription[0];
    }
  }
}
