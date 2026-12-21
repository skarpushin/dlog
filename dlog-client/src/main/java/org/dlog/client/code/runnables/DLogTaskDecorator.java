package org.dlog.client.code.runnables;

import com.google.common.base.Preconditions;
import java.util.function.Supplier;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.LogSpan;
import org.springframework.core.task.TaskDecorator;

/**
 * Decorates tasks executed by Spring's scheduler (invocations of {@code @Scheduled} methods, as
 * well as any other task submitted through the same {@link
 * org.springframework.scheduling.TaskScheduler}) so that each invocation runs within a DLog {@link
 * LogSpan} - see {@link DLogRunnableWrapper} for the actual wrapping behavior.
 *
 * <p>This is the recommended way of decorating {@code @Scheduled} methods since Spring Framework
 * 6.2 (Spring Boot 3.4+) which made {@link TaskDecorator} consistently available for {@code
 * TaskScheduler} variants - e.g. set it on Spring's {@code ThreadPoolTaskScheduler}. Unlike the
 * deprecated {@link ScheduledExecutorServiceWrapper}, it does not replace the application's
 * scheduler: the application keeps using the scheduler it already has (e.g. the one auto-configured
 * by Spring Boot, including {@code spring.task.scheduling.*} settings and graceful shutdown).
 *
 * <p>In Spring Boot applications, decorate the auto-configured scheduler without redefining it
 * (recommended):
 *
 * <pre>
 * &#064;Bean
 * ThreadPoolTaskSchedulerCustomizer dLogTaskDecorator() {
 *   return taskScheduler -&gt; taskScheduler.setTaskDecorator(new DLogTaskDecorator());
 * }
 * </pre>
 *
 * <p>Or define the {@code TaskScheduler} bean yourself (plain Spring):
 *
 * <pre>
 * &#064;Bean
 * TaskScheduler taskScheduler() {
 *   ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
 *   scheduler.setPoolSize(16);
 *   scheduler.setTaskDecorator(new DLogTaskDecorator());
 *   return scheduler;
 * }
 * </pre>
 *
 * <p>By default generated action names are not descriptive enough for scheduled methods, so it is
 * recommended to adjust action name in the first line of the scheduled method, e.g.: {@code
 * DLogContextHolder.get().setAction("Your background task name")}
 *
 * @author sergey.karpushin
 */
public class DLogTaskDecorator implements TaskDecorator {
  private final Supplier<LogSpan> contextModeStrategy;

  public DLogTaskDecorator() {
    this(DLogContextHolder.ROOT);
  }

  public DLogTaskDecorator(Supplier<LogSpan> contextModeStrategy) {
    Preconditions.checkNotNull(contextModeStrategy, "contextModeStrategy must not be null");
    this.contextModeStrategy = contextModeStrategy;
  }

  /**
   * Periodic tasks are decorated once when scheduled, but the returned wrapper is re-invoked on
   * every firing, so each invocation gets a fresh {@link LogSpan}
   */
  @Override
  public Runnable decorate(Runnable runnable) {
    return new DLogRunnableWrapper(runnable, contextModeStrategy);
  }
}
