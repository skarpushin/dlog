package org.dlog.client.code.impl;

import com.google.common.base.Preconditions;
import java.util.Stack;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.dlog.client.code.api.DLogContextFactory;
import org.dlog.client.code.api.DLogContextHolderStrategy;
import org.dlog.client.code.api.LogSpan;
import org.dlog.client.code.api.LoggerContextPropagator;
import org.dlog.client.code.dto.DLogContext;

public class DLogContextHolderStrategyThreadLocalImpl implements DLogContextHolderStrategy {
  private final LoggerContextPropagator loggerContextPropagator;
  private final DLogContextFactory dLogContextFactory;

  protected ThreadLocal<Stack<LogSpan>> data = new ThreadLocal<>();

  public DLogContextHolderStrategyThreadLocalImpl(
      LoggerContextPropagator loggerContextPropagator, DLogContextFactory dLogContextFactory) {
    Preconditions.checkNotNull(loggerContextPropagator, "loggerContextPropagator required");
    Preconditions.checkNotNull(dLogContextFactory, "dLogContextFactory required");
    this.dLogContextFactory = dLogContextFactory;
    this.loggerContextPropagator = loggerContextPropagator;
  }

  @Override
  @Nonnull
  public LogSpan getOrCreate() {
    LogSpan ret = getIfPresent();
    if (ret == null) {
      ret = rootSpan();
    }
    return ret;
  }

  @Nullable
  @Override
  public LogSpan getIfPresent() {
    Stack<LogSpan> stack = data.get();
    if (stack == null) {
      return null;
    }

    return stack.isEmpty() ? null : stack.peek();
  }

  @Nonnull
  @Override
  public LogSpan get() {
    LogSpan ret = getIfPresent();
    Preconditions.checkState(ret != null, "There is no currently initialized span available");
    return ret;
  }

  @Override
  @Nonnull
  public LogSpan spanFromContext(DLogContext context) {
    LogSpanImpl span = buildSpanFromContext(context);
    ensureStack().push(span);
    return span;
  }

  @Nonnull
  @Override
  public LogSpan nestedSpan(DLogContext parentContext) {
    Preconditions.checkNotNull(parentContext, "parentContext required");
    LogSpanImpl span = buildNestedSpan(parentContext);
    ensureStack().push(span);
    return span;
  }

  @Nonnull
  @Override
  public LogSpan nestedSpan(LogSpan parentSpan) {
    Preconditions.checkNotNull(parentSpan, "parentSpan required");
    return nestedSpan(parentSpan.getContext());
  }

  @Nonnull
  @Override
  public LogSpan newSpan() {
    LogSpan parentSpan = getIfPresent();
    return parentSpan == null ? rootSpan() : nestedSpan(parentSpan);
  }

  @Nonnull
  @Override
  public LogSpan rootSpan() {
    LogSpanImpl span = buildRootSpan();
    ensureStack().push(span);
    return span;
  }

  protected LogSpanImpl buildRootSpan() {
    return new LogSpanImpl(dLogContextFactory.createRoot());
  }

  protected LogSpanImpl buildNestedSpan(DLogContext parentContext) {
    return buildSpanFromContext(dLogContextFactory.createNested(parentContext));
  }

  protected LogSpanImpl buildSpanFromContext(DLogContext context) {
    return new LogSpanImpl(context);
  }

  protected Stack<LogSpan> ensureStack() {
    Stack<LogSpan> stack = data.get();
    if (stack == null) {
      data.set(stack = new Stack<>());
    }
    return stack;
  }

  protected class LogSpanImpl implements LogSpan {
    protected final DLogContext context;
    protected Object loggingContextSnapshot;

    public LogSpanImpl(DLogContext context) {
      Preconditions.checkNotNull(context, "context required");
      this.context = context;
      loggingContextSnapshot = loggerContextPropagator.push(context);
    }

    @Override
    public String getTraceId() {
      return context.getTraceId();
    }

    @Override
    public String getParentSpanId() {
      return context.getParentSpanId();
    }

    @Override
    public String getSpanId() {
      return context.getSpanId();
    }

    @Override
    public DLogContext getContext() {
      return context;
    }

    @Override
    public void setAction(String action) {
      loggerContextPropagator.setAction(action);
    }

    @Override
    public void setUser(String user) {
      loggerContextPropagator.setUser(user);
    }

    @Override
    public void setIP(String ip) {
      loggerContextPropagator.setIP(ip);
    }

    @Override
    public void setTenantId(String tenantId) {
      loggerContextPropagator.setTenantId(tenantId);
    }

    @Override
    public void close() {
      //noinspection resource
      LogSpan popped = data.get().pop();
      loggerContextPropagator.pop(loggingContextSnapshot);
      if (data.get().isEmpty()) {
        data.remove();
      }
      Preconditions.checkState(
          popped == this, "Popped Span ID %s doesn't match us %s", popped.getSpanId(), getSpanId());
    }
  }

  @Override
  public LoggerContextPropagator getLoggerContextPropagator() {
    return loggerContextPropagator;
  }

  @Override
  public DLogContextFactory getdLogContextFactory() {
    return dLogContextFactory;
  }
}
