package org.dlog.client.code.runnables;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.DLogContextKeys;
import org.dlog.client.code.api.HasDLogActionName;
import org.dlog.client.code.api.LogSpan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/**
 * Verifies that a runnable decorated by {@link DLogTaskDecorator} (to be set on Spring's {@code
 * TaskScheduler}, e.g. for {@code @Scheduled} methods) runs within a fresh DLog span which is
 * properly closed afterwards.
 */
class DLogTaskDecoratorTest {

  private final DLogTaskDecorator decorator = new DLogTaskDecorator();

  @AfterEach
  void clearMdc() {
    for (String key :
        List.of(
            DLogContextKeys.DLOG_TRACE_ID,
            DLogContextKeys.DLOG_SPAN_ID,
            DLogContextKeys.DLOG_PARENT_SPAN_ID,
            DLogContextKeys.DLOG_ACTION,
            DLogContextKeys.DLOG_IP,
            DLogContextKeys.DLOG_USER,
            DLogContextKeys.DLOG_TENANT_ID)) {
      MDC.remove(key);
    }
  }

  @Test
  void decoratedRunnableRunsInNewRootSpan() {
    AtomicReference<LogSpan> spanInsideTask = new AtomicReference<>();
    AtomicReference<String> traceIdMdcInsideTask = new AtomicReference<>();
    AtomicReference<String> spanIdMdcInsideTask = new AtomicReference<>();
    AtomicReference<String> parentSpanIdMdcInsideTask = new AtomicReference<>();
    assertNull(DLogContextHolder.getIfPresent());

    decorator
        .decorate(
            () -> {
              spanInsideTask.set(DLogContextHolder.getIfPresent());
              traceIdMdcInsideTask.set(MDC.get(DLogContextKeys.DLOG_TRACE_ID));
              spanIdMdcInsideTask.set(MDC.get(DLogContextKeys.DLOG_SPAN_ID));
              parentSpanIdMdcInsideTask.set(MDC.get(DLogContextKeys.DLOG_PARENT_SPAN_ID));
            })
        .run();

    assertNotNull(spanInsideTask.get(), "task must run within a new LogSpan");
    assertEquals(spanInsideTask.get().getTraceId(), traceIdMdcInsideTask.get());
    assertEquals(spanInsideTask.get().getSpanId(), spanIdMdcInsideTask.get());
    assertNull(parentSpanIdMdcInsideTask.get(), "root span has no parent");
  }

  @Test
  void eachDecoratedRunGetsItsOwnTrace() {
    AtomicReference<LogSpan> firstSpan = new AtomicReference<>();
    AtomicReference<LogSpan> secondSpan = new AtomicReference<>();

    decorator.decorate(() -> firstSpan.set(DLogContextHolder.getIfPresent())).run();
    decorator.decorate(() -> secondSpan.set(DLogContextHolder.getIfPresent())).run();

    assertNotEquals(firstSpan.get().getTraceId(), secondSpan.get().getTraceId());
    assertNotEquals(firstSpan.get().getSpanId(), secondSpan.get().getSpanId());
  }

  @Test
  void spanIsClosedAndContextClearedAfterRun() {
    decorator.decorate(() -> {}).run();

    assertNull(DLogContextHolder.getIfPresent());
    assertNull(MDC.get(DLogContextKeys.DLOG_TRACE_ID));
    assertNull(MDC.get(DLogContextKeys.DLOG_SPAN_ID));
    assertNull(MDC.get(DLogContextKeys.DLOG_ACTION));
  }

  @Test
  void actionNameIsTakenFromHasDLogActionName() {
    AtomicReference<String> actionInsideTask = new AtomicReference<>();
    Runnable namedTask =
        new NamedTask(
            "MyScheduledTask", () -> actionInsideTask.set(MDC.get(DLogContextKeys.DLOG_ACTION)));

    decorator.decorate(namedTask).run();

    assertEquals("MyScheduledTask", actionInsideTask.get());
  }

  private record NamedTask(String dLogActionName, Runnable delegate)
      implements Runnable, HasDLogActionName {
    @Override
    public void run() {
      delegate.run();
    }

    @Override
    public String getDLogActionName() {
      return dLogActionName;
    }
  }
}
