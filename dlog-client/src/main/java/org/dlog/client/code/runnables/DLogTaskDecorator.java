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
 * LogSpan}. See {@link DLogRunnableWrapper} for the wrapping behavior.
 *
 * <p>Decorating through {@link TaskDecorator} is the recommended approach since Spring Framework
 * 6.2 (Spring Boot 3.4+), which made {@code TaskDecorator} consistently available to {@code
 * TaskScheduler} variants. Unlike the deprecated {@link ScheduledExecutorServiceWrapper}, it does
 * not replace the application's scheduler. The application keeps using the scheduler it already has
 * (for example the one auto-configured by Spring Boot, including {@code spring.task.scheduling.*}
 * settings and graceful shutdown).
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
 * <p>Default action names are not descriptive for scheduled methods, so the method sets its own
 * action name in its first line, for example {@code DLogContextHolder.get().setAction("Your
 * background task name")}.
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
   * every firing, so each invocation gets a fresh {@link LogSpan}.
   */
  @Override
  public Runnable decorate(Runnable runnable) {
    return new DLogRunnableWrapper(runnable, contextModeStrategy);
  }
}
