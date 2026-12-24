package org.dlog.client.code.runnables;

import com.google.common.base.Preconditions;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.dlog.client.code.api.WrapperFactory;
import org.springframework.util.CollectionUtils;

/**
 * Wraps each task with the injected {@link WrapperFactory} before delegating to the injected {@link
 * ScheduledExecutorService}.
 *
 * @author sergey.karpushin
 * @deprecated Spring resolves a {@code ScheduledExecutorService} bean for {@code @Scheduled}
 *     methods only as a last resort, when no {@link org.springframework.scheduling.TaskScheduler}
 *     bean exists. Any {@code TaskScheduler} bean in the application (including the one
 *     auto-configured by Spring Boot whenever this bean does not make its auto-configuration back
 *     off) silently disables this decoration. Having to provide this bean at all forces Spring
 *     Boot's scheduling auto-configuration to back off entirely, so the thread pool has to be
 *     managed manually instead of relying on {@code spring.task.scheduling.*} settings. Since
 *     Spring Framework 6.2 (Spring Boot 3.4+) {@link org.springframework.core.task.TaskDecorator}
 *     is consistently supported by {@code TaskScheduler} variants and is the intended hook for
 *     decorating task invocations. Use {@link DLogTaskDecorator} applied to the application's
 *     {@code TaskScheduler} instead (see README-client.md, section "Auto-creation of LogSpan
 *     for @Scheduled methods"). This class remains for Spring versions older than 6.2
 */
@Deprecated(since = "1.10.0")
public class ScheduledExecutorServiceWrapper implements ScheduledExecutorService, WrapperFactory {
  private final ScheduledExecutorService delegate;
  private final WrapperFactory wrapperFactory;

  public ScheduledExecutorServiceWrapper(
      ScheduledExecutorService delegate, WrapperFactory wrapperFactory) {
    Preconditions.checkNotNull(delegate, "delegate required");
    Preconditions.checkNotNull(wrapperFactory, "wrapperFactory required");
    this.wrapperFactory = wrapperFactory;
    this.delegate = delegate;
  }

  @Override
  public void shutdown() {
    delegate.shutdown();
  }

  @Override
  public List<Runnable> shutdownNow() {
    return delegate.shutdownNow();
  }

  @Override
  public boolean isShutdown() {
    return delegate.isShutdown();
  }

  @Override
  public boolean isTerminated() {
    return delegate.isTerminated();
  }

  @Override
  public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
    return delegate.awaitTermination(timeout, unit);
  }

  @Override
  public <T> Future<T> submit(Callable<T> task) {
    return delegate.submit(wrap(task));
  }

  @Override
  public <T> Future<T> submit(Runnable task, T result) {
    return delegate.submit(wrap(task), result);
  }

  @Override
  public Future<?> submit(Runnable task) {
    return delegate.submit(wrap(task));
  }

  @Override
  public <T> List<Future<T>> invokeAll(Collection<? extends Callable<T>> tasks)
      throws InterruptedException {
    return delegate.invokeAll(wrap(tasks));
  }

  @Override
  public <T> List<Future<T>> invokeAll(
      Collection<? extends Callable<T>> tasks, long timeout, TimeUnit unit)
      throws InterruptedException {
    return delegate.invokeAll(wrap(tasks), timeout, unit);
  }

  @Override
  public <T> T invokeAny(Collection<? extends Callable<T>> tasks)
      throws InterruptedException, ExecutionException {
    return delegate.invokeAny(wrap(tasks));
  }

  @Override
  public <T> T invokeAny(Collection<? extends Callable<T>> tasks, long timeout, TimeUnit unit)
      throws InterruptedException, ExecutionException, TimeoutException {
    return delegate.invokeAny(wrap(tasks), timeout, unit);
  }

  @Override
  public void execute(Runnable command) {
    delegate.execute(wrap(command));
  }

  @Override
  public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
    return delegate.schedule(wrap(command), delay, unit);
  }

  @Override
  public <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
    return delegate.schedule(wrap(callable), delay, unit);
  }

  @Override
  public ScheduledFuture<?> scheduleAtFixedRate(
      Runnable command, long initialDelay, long period, TimeUnit unit) {
    return delegate.scheduleAtFixedRate(wrap(command), initialDelay, period, unit);
  }

  @Override
  public ScheduledFuture<?> scheduleWithFixedDelay(
      Runnable command, long initialDelay, long delay, TimeUnit unit) {
    return delegate.scheduleWithFixedDelay(wrap(command), initialDelay, delay, unit);
  }

  @Override
  public Runnable wrap(Runnable runnable) {
    return wrapperFactory.wrap(runnable);
  }

  @Override
  public <V> Callable<V> wrap(Callable<V> callable) {
    return wrapperFactory.wrap(callable);
  }

  private <T> Collection<? extends Callable<T>> wrap(Collection<? extends Callable<T>> tasks) {
    if (CollectionUtils.isEmpty(tasks)) {
      return tasks;
    }
    return tasks.stream().map(this::wrap).collect(Collectors.toList());
  }
}
