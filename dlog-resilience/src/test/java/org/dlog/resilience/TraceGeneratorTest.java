package org.dlog.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.dlog.client.appender.log4j2.DLogAppender;
import org.dlog.client.code.log4j2.LoggerContextPropagatorLog4j2Impl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TraceGeneratorTest {

  private LoggerContext loggerContext;
  private LoggerConfig loggerConfig;
  private CapturingAppender capture;

  @BeforeEach
  void attachCapturingAppender() {
    loggerContext = (LoggerContext) LogManager.getContext(false);
    loggerConfig = loggerContext.getConfiguration().getLoggerConfig(TraceGenerator.LOGGER_NAME);
    // The real appender must not receive (or buffer) test events
    if (DLogAppender.INSTANCE != null) {
      DLogAppender.INSTANCE.disable();
    }
    capture = new CapturingAppender();
    capture.start();
    loggerConfig.addAppender(capture, Level.DEBUG, null);
    loggerConfig.setLevel(Level.DEBUG);
    loggerContext.updateLoggers();
  }

  @AfterEach
  void detachCapturingAppender() {
    loggerConfig.removeAppender(capture.getName());
    loggerContext.updateLoggers();
    capture.stop();
  }

  private static GeneratorConfig smallConfig() {
    GeneratorConfig config = new GeneratorConfig();
    config.setMaxEvents(50);
    config.setMaxMessageBytes(2000);
    config.setExceptionRate(1.0);
    return config;
  }

  private TraceReferenceDto generate(GeneratorConfig config, long seed) {
    TraceGenerator generator = new TraceGenerator(config, new Random(seed));
    return generator.generateTrace();
  }

  private static String contextValue(LogEvent event, String key) {
    return event.getContextData().getValue(key);
  }

  private List<LogEvent> capturedEvents() {
    synchronized (capture.events) {
      return new ArrayList<>(capture.events);
    }
  }

  @Test
  void sameSeedProducesIdenticalTraces() {
    GeneratorConfig config = smallConfig();
    TraceReferenceDto first = generate(config, 12345L);
    List<LogEvent> firstEvents = capturedEvents();
    capture.events.clear();
    TraceReferenceDto second = generate(config, 12345L);
    List<LogEvent> secondEvents = capturedEvents();

    assertEquals(first.getEventCount(), second.getEventCount());
    assertEquals(first.getLineCount(), second.getLineCount());
    assertEquals(first.getTotalMessagesLength(), second.getTotalMessagesLength());
    assertEquals(first.getMessagesHash(), second.getMessagesHash());
    assertEquals(firstEvents.size(), secondEvents.size());
    for (int i = 0; i < firstEvents.size(); i++) {
      assertEquals(
          firstEvents.get(i).getMessage().getFormattedMessage(),
          secondEvents.get(i).getMessage().getFormattedMessage());
      assertEquals(firstEvents.get(i).getLevel(), secondEvents.get(i).getLevel());
      assertEquals(firstEvents.get(i).getThrown() == null, secondEvents.get(i).getThrown() == null);
      // the picked action and user are seeded too, so they must be identical as well
      assertEquals(
          contextValue(firstEvents.get(i), LoggerContextPropagatorLog4j2Impl.DLOG_ACTION),
          contextValue(secondEvents.get(i), LoggerContextPropagatorLog4j2Impl.DLOG_ACTION));
      assertEquals(
          contextValue(firstEvents.get(i), LoggerContextPropagatorLog4j2Impl.DLOG_USER),
          contextValue(secondEvents.get(i), LoggerContextPropagatorLog4j2Impl.DLOG_USER));
    }
    // trace ids come from the client's random generator, so they differ between runs
    assertNotEquals(first.getTraceId(), second.getTraceId());
  }

  @Test
  void eventsStayWithinConfiguredBounds() {
    GeneratorConfig config = smallConfig();
    TraceReferenceDto reference = generate(config, 7L);
    // The captured events are exactly what the generator passed to slf4j, so comparing the
    // reference metrics against them asserts the slf4j-side semantics of the reference data
    List<LogEvent> events = capturedEvents();

    assertEquals(events.size(), reference.getEventCount());
    assertTrue(reference.getEventCount() >= 1);
    assertTrue(reference.getEventCount() <= config.getMaxEvents());
    long totalMessagesLength = 0;
    String traceAction = null;
    String traceUser = null;
    for (LogEvent event : events) {
      String message = event.getMessage().getFormattedMessage();
      long messageBytes = message.getBytes(StandardCharsets.UTF_8).length;
      assertTrue(messageBytes <= config.getMaxMessageBytes());
      totalMessagesLength += messageBytes;
      assertFalse(message.isEmpty());
      String traceId =
          event.getContextData().getValue(LoggerContextPropagatorLog4j2Impl.DLOG_TRACE_ID);
      String spanId =
          event.getContextData().getValue(LoggerContextPropagatorLog4j2Impl.DLOG_SPAN_ID);
      assertEquals(traceId, spanId);
      assertEquals(reference.getTraceId(), traceId);
      // action and user are picked once per trace and stay constant for all its events
      String action = contextValue(event, LoggerContextPropagatorLog4j2Impl.DLOG_ACTION);
      String user = contextValue(event, LoggerContextPropagatorLog4j2Impl.DLOG_USER);
      assertNotNull(action);
      assertNotNull(user);
      if (traceAction == null) {
        traceAction = action;
        traceUser = user;
        assertTrue(action.matches("(GET|POST|PUT|PATCH|DELETE) /\\S+"));
      } else {
        assertEquals(traceAction, action);
        assertEquals(traceUser, user);
      }
    }
    assertEquals(reference.getTotalMessagesLength(), totalMessagesLength);
    assertTrue(totalMessagesLength <= (long) config.getMaxEvents() * config.getMaxMessageBytes());
  }

  @Test
  void hashMatchesMessages() throws Exception {
    GeneratorConfig config = smallConfig();
    TraceReferenceDto reference = generate(config, 99L);
    List<LogEvent> events = capturedEvents();

    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    for (LogEvent event : events) {
      digest.update(event.getMessage().getFormattedMessage().getBytes(StandardCharsets.UTF_8));
      digest.update((byte) '\n');
    }
    assertEquals(toHex(digest.digest()), reference.getMessagesHash());
  }

  @Test
  void lineCountCountsMessageLinesAndExceptionBlocks() {
    GeneratorConfig config = smallConfig();
    TraceReferenceDto reference = generate(config, 5L);
    List<LogEvent> events = capturedEvents();

    long expected = 0;
    for (LogEvent event : events) {
      expected += 1 + countNewlines(event.getMessage().getFormattedMessage());
      for (Throwable t = event.getThrown(); t != null; t = t.getCause()) {
        expected += 1 + t.getStackTrace().length;
      }
    }
    assertEquals(expected, reference.getLineCount());
  }

  @Test
  void exceptionRecordIsLastAndError() {
    GeneratorConfig config = smallConfig();
    generate(config, 3L);
    List<LogEvent> events = capturedEvents();

    LogEvent last = events.get(events.size() - 1);
    assertEquals(Level.ERROR, last.getLevel());
    assertNotNull(last.getThrown());
    int causeDepth = 0;
    for (Throwable t = last.getThrown(); t != null; t = t.getCause()) {
      causeDepth++;
      assertTrue(t.getStackTrace().length >= 2);
    }
    assertTrue(causeDepth >= 1);
    assertTrue(causeDepth <= 3);
    for (int i = 0; i < events.size() - 1; i++) {
      assertNull(events.get(i).getThrown());
      assertNotEquals(Level.ERROR, events.get(i).getLevel());
    }
  }

  @Test
  void zeroExceptionRateProducesNoExceptions() {
    GeneratorConfig config = smallConfig();
    config.setExceptionRate(0.0);
    generate(config, 3L);
    List<LogEvent> events = capturedEvents();

    for (LogEvent event : events) {
      assertNull(event.getThrown());
      assertTrue(List.of(Level.INFO, Level.WARN, Level.DEBUG).contains(event.getLevel()));
    }
  }

  @Test
  void traceIdsAreClientGeneratedAndUnique() {
    GeneratorConfig config = smallConfig();
    config.setMaxEvents(1);
    TraceGenerator generator = new TraceGenerator(config, new Random(77L));
    Set<String> ids = new HashSet<>();
    for (int i = 0; i < 100; i++) {
      TraceReferenceDto reference = generator.generateTrace();
      assertTrue(reference.getTraceId().matches("[A-Za-z0-9_]{8}"));
      ids.add(reference.getTraceId());
    }
    assertEquals(100, ids.size());
  }

  @Test
  void tracesPickRandomActionsAndUsersFromGeneratedPools() {
    GeneratorConfig config = smallConfig();
    config.setMaxEvents(1);
    TraceGenerator generator = new TraceGenerator(config, new Random(31L));

    List<String> actions = generator.getHttpActions();
    List<String> users = generator.getUsers();
    assertEquals(TraceGenerator.HTTP_ACTION_POOL_SIZE, actions.size());
    assertEquals(TraceGenerator.USER_POOL_SIZE, users.size());
    assertEquals(TraceGenerator.HTTP_ACTION_POOL_SIZE, new HashSet<>(actions).size());
    assertEquals(TraceGenerator.USER_POOL_SIZE, new HashSet<>(users).size());
    for (String action : actions) {
      assertTrue(action.matches("(GET|POST|PUT|PATCH|DELETE) /\\S+"));
    }

    Set<String> seenActions = new HashSet<>();
    Set<String> seenUsers = new HashSet<>();
    for (int i = 0; i < 50; i++) {
      generator.generateTrace();
      LogEvent event = capturedEvents().get(0);
      seenActions.add(contextValue(event, LoggerContextPropagatorLog4j2Impl.DLOG_ACTION));
      seenUsers.add(contextValue(event, LoggerContextPropagatorLog4j2Impl.DLOG_USER));
      capture.events.clear();
    }
    assertTrue(actions.containsAll(seenActions));
    assertTrue(users.containsAll(seenUsers));
    // picks are random per trace, so a run of 50 traces must not collapse onto a single value
    assertTrue(seenActions.size() > 1);
    assertTrue(seenUsers.size() > 1);
  }

  @Test
  void pacingHookRunsOncePerGeneratedEvent() {
    GeneratorConfig config = smallConfig();
    AtomicInteger pacedEvents = new AtomicInteger();
    TraceGenerator generator =
        new TraceGenerator(config, new Random(11L), pacedEvents::incrementAndGet);

    TraceReferenceDto reference = generator.generateTrace();

    assertEquals(reference.getEventCount(), pacedEvents.get());
  }

  private static long countNewlines(String message) {
    long newlines = 0;
    for (int i = 0; i < message.length(); i++) {
      if (message.charAt(i) == '\n') {
        newlines++;
      }
    }
    return newlines;
  }

  private static String toHex(byte[] bytes) {
    StringBuilder hex = new StringBuilder(bytes.length * 2);
    for (byte b : bytes) {
      hex.append(String.format("%02x", b));
    }
    return hex.toString();
  }

  /** Collects events synchronously on the logging thread. */
  private static final class CapturingAppender extends AbstractAppender {
    final List<LogEvent> events = new ArrayList<>();

    CapturingAppender() {
      super("resilience-test-capture", null, null, true, Property.EMPTY_ARRAY);
    }

    @Override
    public void append(LogEvent event) {
      synchronized (events) {
        events.add(event.toImmutable());
      }
    }
  }
}
