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
import org.dlog.client.code.utils.ThrowingRunnable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * An EntryPoint and "convenience" class for initializing DLog spans and getting access to current
 * span if needed.
 *
 * <p>In majority of cases supposed to be used as:
 *
 * <pre>
 * try (LogSpan ignored = DLogContextHolder.newSpan("name-of-the-current-action")) {
 *   // ... you code goes here
 * }
 * </pre>
 *
 * It also has other methods to fine-tune logging behavior as/if needed
 */
public class DLogContextHolder {
  private static final Logger log = LoggerFactory.getLogger(DLogContextHolder.class);

  /** An alias for {@link #newSpan()} */
  public static final Supplier<LogSpan> NEW_SPAN = DLogContextHolder::newSpan;

  /** An alias for {@link #rootSpan()} */
  public static final Supplier<LogSpan> ROOT = DLogContextHolder::rootSpan;

  private static final Object syncRoot = new Object();

  /** A strategy that will actually implement all methods. Can be customized via */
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

  /**
   * @return traceId or null if none available
   */
  @Nullable
  public static String findTraceId() {
    LogSpan logSpan = getIfPresent();
    if (logSpan == null) {
      return null;
    }
    return logSpan.getTraceId();
  }

  /**
   * @return Current span or new span if no current span available
   */
  @Nonnull
  public static LogSpan getOrCreate() {
    return getStrategy().getOrCreate();
  }

  /**
   * @return Current span or null if no current span is available
   */
  @Nullable
  public static LogSpan getIfPresent() {
    return getStrategy().getIfPresent();
  }

  /**
   * @return Current span
   * @throws IllegalStateException if no span is currently initialized
   */
  @Nonnull
  public static LogSpan get() {
    return getStrategy().get();
  }

  /**
   * @return a new span that is child to provided context. You must close this span once you've
   *     done. Best use it together with try-with-resources
   * @throws IllegalArgumentException in case argument is invalid
   */
  @Nonnull
  public static LogSpan nestedSpan(DLogContext parentContext) {
    return getStrategy().nestedSpan(parentContext);
  }

  /**
   * @return a new span that is child to provided context. You must close this span once you've
   *     done. Best use it together with try-with-resources
   * @throws IllegalArgumentException in case argument is invalid
   */
  @Nonnull
  public static LogSpan nestedSpan(DLogContext parentContext, String actionName) {
    LogSpan ret = nestedSpan(parentContext);
    ret.setAction(actionName);
    return ret;
  }

  /**
   * @return a new span that is child to provided context. You must close this span once you've
   *     done. Best use it together with try-with-resources
   * @throws IllegalArgumentException in case argument is invalid
   */
  @Nonnull
  public static LogSpan nestedSpan(LogSpan parentSpan) {
    return getStrategy().nestedSpan(parentSpan);
  }

  /**
   * Opens a nested span based only on traceId and parentSpanId (e.g. received from HTTP headers of
   * an incoming request or from a message/event envelope). The ID of the new span is generated
   * automatically, so the created span becomes a child of the (possibly remote) span with given
   * parentSpanId, still belonging to the same trace with given traceId.
   *
   * @return a new span that is child to provided parentSpanId within provided traceId. You must
   *     close this span once you've done. Best use it together with try-with-resources
   * @throws IllegalArgumentException in case argument is invalid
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
   * Opens a nested span based only on traceId and parentSpanId (e.g. received from HTTP headers of
   * an incoming request or from a message/event envelope). The ID of the new span is generated
   * automatically, so the created span becomes a child of the (possibly remote) span with given
   * parentSpanId, still belonging to the same trace with given traceId.
   *
   * @return a new span that is child to provided parentSpanId within provided traceId. You must
   *     close this span once you've done. Best use it together with try-with-resources
   * @throws IllegalArgumentException in case argument is invalid
   */
  @Nonnull
  public static LogSpan nestedSpan(String traceId, String parentSpanId, String actionName) {
    LogSpan ret = nestedSpan(traceId, parentSpanId);
    ret.setAction(actionName);
    return ret;
  }

  /**
   * @return a new span that is child to provided context. You must close this span once you've
   *     done. Best use it together with try-with-resources
   * @throws IllegalArgumentException in case argument is invalid
   */
  @Nonnull
  public static LogSpan nestedSpan(LogSpan parentSpan, String actionName) {
    LogSpan ret = nestedSpan(parentSpan);
    ret.setAction(actionName);
    return ret;
  }

  /**
   * @return Nested span if current span is available (see {@link #getIfPresent()}). Or root span if
   *     no current span is available right now. You must close this span once you've done. Best use
   *     it together with try-with-resources
   */
  @Nonnull
  public static LogSpan newSpan() {
    return getStrategy().newSpan();
  }

  /**
   * @return Nested span if current span is available (see {@link #getIfPresent()}). Or root span if
   *     no current span is available right now. You must close this span once you've done. Best use
   *     it together with try-with-resources
   */
  @Nonnull
  public static LogSpan newSpan(String actionName) {
    LogSpan ret = newSpan();
    ret.setAction(actionName);
    return ret;
  }

  /**
   * Wraps given runnable in a new span. If it throws an exception, it will be logged and NOT
   * propagated.
   */
  public static void inNewSpanNoThrow(String action, ThrowingRunnable runnable) {
    try (LogSpan ignore = newSpan(action)) {
      try {
        runnable.run();
      } catch (Throwable t) {
        log.error("Action '{}' failed with an exception", action, t);
      }
    }
  }

  /**
   * Wraps given runnable in a new span. If it throws an exception, it will be logged and rethrown.
   */
  public static void inNewSpanRethrow(String action, ThrowingRunnable runnable) throws Exception {
    try (LogSpan ignore = newSpan(action)) {
      try {
        runnable.run();
      } catch (RuntimeException re) {
        log.error("Action '{}' failed with a RuntimeException", action, re);
        throw re;
      } catch (Exception t) {
        log.error("Action '{}' failed with an Exception", action, t);
        throw t;
      }
    }
  }

  /**
   * @return a new span that is initialized from provided context. You must close this span once
   *     you've done. Best use it together with try-with-resources
   */
  @Nonnull
  public static LogSpan spanFromContext(DLogContext context) {
    return getStrategy().spanFromContext(context);
  }

  /**
   * @return a new root span (even if there is already some span available this will create totally
   *     new span). You must close this span once you've done. Best use it together with
   *     try-with-resources
   */
  @Nonnull
  public static LogSpan rootSpan() {
    return getStrategy().rootSpan();
  }

  /**
   * @return a new root span (even if there is already some span available this will create totally
   *     new span). You must close this span once you've done. Best use it together with
   *     try-with-resources
   */
  @Nonnull
  public static LogSpan rootSpan(String actionName) {
    LogSpan ret = rootSpan();
    ret.setAction(actionName);
    return ret;
  }

  /**
   * Wraps given runnable in a root span. If it throws an exception, it will be logged and NOT
   * propagated.
   */
  public static void inRootSpanNoThrow(String action, ThrowingRunnable runnable) {
    try (LogSpan ignore = rootSpan(action)) {
      try {
        runnable.run();
      } catch (Throwable t) {
        log.error("Action '{}' failed with an exception", action, t);
      }
    }
  }

  /**
   * Wraps given runnable in a root span. If it throws an exception, it will be logged and rethrown.
   */
  public static void inRootSpanRethrow(String action, ThrowingRunnable runnable) throws Exception {
    try (LogSpan ignore = rootSpan(action)) {
      try {
        runnable.run();
      } catch (RuntimeException re) {
        log.error("Action '{}' failed with a RuntimeException", action, re);
        throw re;
      } catch (Exception t) {
        log.error("Action '{}' failed with an Exception", action, t);
        throw t;
      }
    }
  }
}
