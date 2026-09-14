package org.dlog.client.code.runnables;

import java.util.concurrent.Callable;
import java.util.function.Supplier;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.LogSpan;
import org.dlog.client.code.api.WrapperFactory;

public class WrapperFactoryDLogImpl implements WrapperFactory {
  private final Supplier<LogSpan> contextModeStrategy;

  public WrapperFactoryDLogImpl() {
    this(DLogContextHolder.ROOT);
  }

  public WrapperFactoryDLogImpl(Supplier<LogSpan> contextModeStrategy) {
    this.contextModeStrategy = contextModeStrategy;
  }

  @Override
  public Runnable wrap(Runnable runnable) {
    return new DLogRunnableWrapper(runnable, contextModeStrategy);
  }

  @Override
  public <V> Callable<V> wrap(Callable<V> callable) {
    return new DLogCallableWrapper<>(callable, contextModeStrategy);
  }
}
