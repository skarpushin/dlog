package org.dlog.client.code.runnables;

import com.google.common.base.Preconditions;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.HasDLogActionName;
import org.dlog.client.code.api.LogSpan;

public class DLogCallableWrapper<T> implements Callable<T> {
  private final Callable<T> delegate;
  private final Supplier<LogSpan> contextModeStrategy;

  public DLogCallableWrapper(Callable<T> delegate) {
    this(delegate, DLogContextHolder.ROOT);
  }

  public DLogCallableWrapper(Callable<T> delegate, Supplier<LogSpan> contextModeStrategy) {
    Preconditions.checkNotNull(delegate, "delegate must not be null");
    Preconditions.checkNotNull(contextModeStrategy, "contextModeStrategy must not be null");

    this.delegate = delegate;
    this.contextModeStrategy = contextModeStrategy;
  }

  @Override
  public T call() throws Exception {
    try (LogSpan logSpan = contextModeStrategy.get()) {
      if (delegate instanceof HasDLogActionName) {
        logSpan.setAction(((HasDLogActionName) delegate).getDLogActionName());
      } else {
        logSpan.setAction(HasDLogActionName.DEFAULT_ACTION_NAME_BUILDER.apply(delegate));
      }
      return delegate.call();
    }
  }
}
