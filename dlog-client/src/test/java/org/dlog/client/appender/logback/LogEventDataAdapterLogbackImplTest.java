package org.dlog.client.appender.logback;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import java.util.List;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.code.api.DLogContextKeys;
import org.dlog.shared.dto.ExceptionDescription;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Verifies the mapping of a Logback {@code LoggingEvent} onto the transport-neutral adapter. */
class LogEventDataAdapterLogbackImplTest {

  private final LoggerContext context = newLoggerContext();

  @AfterEach
  void cleanMdc() {
    for (String key :
        List.of(
            DLogContextKeys.DLOG_TRACE_ID,
            DLogContextKeys.DLOG_SPAN_ID,
            DLogContextKeys.DLOG_PARENT_SPAN_ID,
            DLogContextKeys.DLOG_ACTION,
            DLogContextKeys.DLOG_USER,
            DLogContextKeys.DLOG_IP,
            DLogContextKeys.DLOG_TENANT_ID)) {
      context.getMDCAdapter().remove(key);
    }
  }

  @Test
  void mapsPlainEventFields() {
    context.getMDCAdapter().put(DLogContextKeys.DLOG_TRACE_ID, "trace-1");
    context.getMDCAdapter().put(DLogContextKeys.DLOG_SPAN_ID, "span-1");
    context.getMDCAdapter().put(DLogContextKeys.DLOG_PARENT_SPAN_ID, "parent-1");
    context.getMDCAdapter().put(DLogContextKeys.DLOG_ACTION, "DoThing");
    context.getMDCAdapter().put(DLogContextKeys.DLOG_USER, "alice");
    context.getMDCAdapter().put(DLogContextKeys.DLOG_IP, "10.0.0.1");
    context.getMDCAdapter().put(DLogContextKeys.DLOG_TENANT_ID, "tenant-42");

    long before = System.currentTimeMillis();
    LoggingEvent event =
        new LoggingEvent(
            getClass().getName(),
            context.getLogger("com.example.Mapper"),
            Level.WARN,
            "hello {}",
            null,
            new Object[] {"world"});
    long after = System.currentTimeMillis();

    LogEventDataAdapter adapter = new LogEventDataAdapterLogbackImpl(event);

    assertTrue(adapter.getTimeStamp() >= before && adapter.getTimeStamp() <= after);
    assertEquals("WARN", adapter.getSeverity());
    assertEquals("trace-1", adapter.getTraceId());
    assertEquals("span-1", adapter.getSpanId());
    assertEquals("parent-1", adapter.getParentSpanId());
    assertEquals("DoThing", adapter.getAction());
    assertEquals("alice", adapter.getUser());
    assertEquals("10.0.0.1", adapter.getIp());
    assertEquals("tenant-42", adapter.getTenantId());
    assertEquals(Thread.currentThread().getName(), adapter.getThread());
    assertEquals("com.example.Mapper", adapter.getLoggerName());
    assertEquals("hello world", adapter.getMessage());
    assertNull(adapter.getExceptionsChain());
  }

  @Test
  void mapsExceptionChainWithStackTraces() {
    Throwable thrown = new IllegalStateException("root cause");
    LoggingEvent event =
        new LoggingEvent(
            getClass().getName(),
            context.getLogger("com.example.Mapper"),
            Level.ERROR,
            "failed",
            thrown,
            null);

    ExceptionDescription[] chain = new LogEventDataAdapterLogbackImpl(event).getExceptionsChain();

    assertEquals(1, chain.length);
    assertEquals(IllegalStateException.class.getName(), chain[0].getExceptionClass());
    assertEquals("root cause", chain[0].getMessage());
    assertEquals(thrown.getStackTrace().length, chain[0].getStackTrace().length);
    StackTraceElement topFrame = thrown.getStackTrace()[0];
    assertEquals(topFrame.getClassName(), chain[0].getStackTrace()[0].getClassName());
    assertEquals(topFrame.getMethodName(), chain[0].getStackTrace()[0].getMethodName());
  }

  @Test
  void missingContextKeysMapToNull() {
    LoggingEvent event =
        new LoggingEvent(
            getClass().getName(),
            context.getLogger("com.example.Mapper"),
            Level.INFO,
            "plain",
            null,
            null);

    LogEventDataAdapter adapter = new LogEventDataAdapterLogbackImpl(event);

    assertNull(adapter.getTraceId());
    assertNull(adapter.getSpanId());
    assertNull(adapter.getParentSpanId());
    assertNull(adapter.getAction());
    assertNull(adapter.getUser());
    assertNull(adapter.getIp());
    assertNull(adapter.getTenantId());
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
}
