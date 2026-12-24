package org.dlog.client.code;

import com.google.common.base.Preconditions;
import java.util.function.Supplier;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.dlog.client.code.api.DLogContextHolderStrategy;
import org.dlog.client.code.api.LogSpan;
import org.dlog.client.code.dto.DLogContext;
import org.dlog.client.code.dto.DLogInputParameters;
import org.dlog.client.code.impl.DLogContextFactoryImpl;
import org.dlog.client.code.impl.DLogContextHolderStrategyThreadLocalImpl;
import org.dlog.client.code.impl.TraceIdGeneratorAlphaNumericImpl;
import org.dlog.client.code.log4j2.LoggerContextPropagatorLog4j2Impl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Provides the entry point and convenience methods for initializing DLog spans and for getting
 * access to the current span when needed.
 *
 * <p>Typical usage wraps a unit of work in try-with-resources around {@link #newSpan(String)}:
 *
 * <pre>
 * try (LogSpan ignored = DLogContextHolder.newSpan("name-of-the-current-action")) {
 *   // ... your code goes here
 * }
 * </pre>
 *
 * Other methods adjust the behavior when needed.
 */
public class DLogContextHolder {
  private static final Logger log = LoggerFactory.getLogger(DLogContextHolder.class);

  /** An alias for {@link #newSpan()}. */
  public static final Supplier<LogSpan> NEW_SPAN = DLogContextHolder::newSpan;

  /** An alias for {@link #rootSpan()}. */
  public static final Supplier<LogSpan> ROOT = DLogContextHolder::rootSpan;

  private static final Object syncRoot = new Object();

  /**
   * The strategy that implements the methods of this class; {@link
   * #setStrategy(DLogContextHolderStrategy)} replaces it.
   */
  private static volatile DLogContextHolderStrategy strategy;

  public static void setStrategy(DLogContextHolderStrategy strategy) {
    Preconditions.checkNotNull(strategy, "strategy required");
    DLogContextHolder.strategy = strategy;
  }

  public static DLogContextHolderStrategy getStrategy() {
    if (strategy == null) {
      synchronized (syncRoot) {
        if (strategy == null) {
          strategy =
              new DLogContextHolderStrategyThreadLocalImpl(
                  new LoggerContextPropagatorLog4j2Impl(),
                  new DLogContextFactoryImpl(new TraceIdGeneratorAlphaNumericImpl()));
        }
      }
    }

    return strategy;
  }

  /** Returns the current trace ID, or {@code null} when no span is open. */
  @Nullable
  public static String findTraceId() {
    LogSpan logSpan = getIfPresent();
    if (logSpan == null) {
      return null;
    }
    return logSpan.getTraceId();
  }

  /** Returns the current span, or a new root span when no span is current. */
  @Nonnull
  public static LogSpan getOrCreate() {
    return getStrategy().getOrCreate();
  }

  /** Returns the current span, or {@code null} when no span is current. */
  @Nullable
  public static LogSpan getIfPresent() {
    return getStrategy().getIfPresent();
  }

  /**
   * Returns the current span.
   *
   * @throws IllegalStateException if no span is currently initialized
   */
  @Nonnull
  public static LogSpan get() {
    return getStrategy().get();
  }

  /**
   * Retrieves a helper that runs work in the span that is currently open. No span needs to be open,
   * and the helper closes no span. The work may run on another thread to continue the span there.
   */
  @Nonnull
  public static LogSpanRunner sameSpanRunner() {
    return new LogSpanRunnerImpl(findCurrentContext(), DLogContextHolder::spanFromContext);
  }

  /**
   * Retrieves a helper that runs work in a new span nested in the one that is currently open. No
   * span needs to be open, and the helper closes no span.
   */
  @Nonnull
  public static LogSpanRunner nestedSpanRunner() {
    return new LogSpanRunnerImpl(findCurrentContext(), DLogContextHolder::nestedSpan);
  }

  @Nullable
  private static DLogContext findCurrentContext() {
    LogSpan current = getIfPresent();
    return current == null ? null : current.getContext();
  }

  /**
   * Opens a span nested in the given context. The caller closes the returned span, preferably with
   * try-with-resources.
   *
   * @param parentContext context in which the new span is nested
   * @throws IllegalArgumentException if the given context is invalid
   */
  @Nonnull
  public static LogSpan nestedSpan(DLogContext parentContext) {
    return getStrategy().nestedSpan(parentContext);
  }

  /**
   * Opens a span nested in the given context and sets the given action name on it; see {@link
   * #nestedSpan(DLogContext)} for the close rule.
   *
   * @param parentContext context in which the new span is nested
   * @param actionName action name to set on the new span
   * @throws IllegalArgumentException if the given context is invalid
   */
  @Nonnull
  public static LogSpan nestedSpan(DLogContext parentContext, String actionName) {
    LogSpan ret = nestedSpan(parentContext);
    ret.setAction(actionName);
    return ret;
  }

  /**
   * Opens a span nested in the given span; see {@link #nestedSpan(DLogContext)} for the close rule.
   *
   * @param parentSpan span in which the new span is nested
   * @throws IllegalArgumentException if the given span is invalid
   */
  @Nonnull
  public static LogSpan nestedSpan(LogSpan parentSpan) {
    return getStrategy().nestedSpan(parentSpan);
  }

  /**
   * Opens a nested span based only on traceId and parentSpanId (e.g. received from HTTP headers of
   * an incoming request or from a message/event envelope). The ID of the new span is generated
   * automatically, so the created span becomes a child of the (possibly remote) span with given
   * parentSpanId, still belonging to the same trace with given traceId. The caller closes the
   * returned span, preferably with try-with-resources.
   *
   * @param traceId trace ID of the span to continue
   * @param parentSpanId parent span ID of the span to continue
   * @throws IllegalArgumentException if the given arguments are invalid
   */
  @Nonnull
  public static LogSpan nestedSpan(String traceId, String parentSpanId) {
    Preconditions.checkNotNull(traceId, "traceId required");
    Preconditions.checkNotNull(parentSpanId, "parentSpanId required");

    DLogInputParameters inputParameters = new DLogInputParameters();
    inputParameters.setTraceId(traceId);
    inputParameters.setParentSpanId(parentSpanId);

    DLogContextHolderStrategy currentStrategy = getStrategy();
    DLogContext context = currentStrategy.getdLogContextFactory().createNested(inputParameters);
    return currentStrategy.spanFromContext(context);
  }

  /**
   * Opens a nested span as {@link #nestedSpan(String, String)} does, and sets the given action name
   * on it.
   *
   * @param traceId trace ID of the span to continue
   * @param parentSpanId parent span ID of the span to continue
   * @param actionName action name to set on the new span
   * @throws IllegalArgumentException if the given arguments are invalid
   */
  @Nonnull
  public static LogSpan nestedSpan(String traceId, String parentSpanId, String actionName) {
    LogSpan ret = nestedSpan(traceId, parentSpanId);
    ret.setAction(actionName);
    return ret;
  }

  /**
   * Opens a span nested in the given span and sets the given action name on it; see {@link
   * #nestedSpan(DLogContext)} for the close rule.
   *
   * @param parentSpan span in which the new span is nested
   * @param actionName action name to set on the new span
   * @throws IllegalArgumentException if the given span is invalid
   */
  @Nonnull
  public static LogSpan nestedSpan(LogSpan parentSpan, String actionName) {
    LogSpan ret = nestedSpan(parentSpan);
    ret.setAction(actionName);
    return ret;
  }

  /**
   * Returns a span nested in the current span, or a root span when no span is current. The caller
   * closes it (see {@link #nestedSpan(DLogContext)}).
   */
  @Nonnull
  public static LogSpan newSpan() {
    return getStrategy().newSpan();
  }

  /**
   * Returns a span as {@link #newSpan()} does, and sets the given action name on it.
   *
   * @param actionName action name to set on the new span
   */
  @Nonnull
  public static LogSpan newSpan(String actionName) {
    LogSpan ret = newSpan();
    ret.setAction(actionName);
    return ret;
  }

  /**
   * Returns a span that is initialized from the given context. The caller closes it (see {@link
   * #nestedSpan(DLogContext)}).
   *
   * @param context context from which the span is initialized
   */
  @Nonnull
  public static LogSpan spanFromContext(DLogContext context) {
    return getStrategy().spanFromContext(context);
  }

  /**
   * Creates and returns a new root span, even when another span is current. The caller closes it
   * (see {@link #nestedSpan(DLogContext)}).
   */
  @Nonnull
  public static LogSpan rootSpan() {
    return getStrategy().rootSpan();
  }

  /**
   * Returns a root span as {@link #rootSpan()} does, and sets the given action name on it.
   *
   * @param actionName action name to set on the new span
   */
  @Nonnull
  public static LogSpan rootSpan(String actionName) {
    LogSpan ret = rootSpan();
    ret.setAction(actionName);
    return ret;
  }
}
