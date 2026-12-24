package org.dlog.client.code.api;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.dlog.client.code.dto.DLogContext;

public interface DLogContextHolderStrategy {

  /** Returns the current span, or a new root span when no span is current. */
  @Nonnull
  LogSpan getOrCreate();

  /** Returns the current span, or {@code null} when no span is current. */
  @Nullable
  LogSpan getIfPresent();

  /**
   * Opens a span nested in the given context. The caller closes the returned span, preferably with
   * try-with-resources.
   *
   * @param parentContext context in which the new span is nested
   * @throws IllegalArgumentException if the given context is invalid
   */
  @Nonnull
  LogSpan nestedSpan(DLogContext parentContext);

  /**
   * Opens a span nested in the given span; see {@link #nestedSpan(DLogContext)} for the close rule.
   *
   * @param parentSpan span in which the new span is nested
   * @throws IllegalArgumentException if the given span is invalid
   */
  @Nonnull
  LogSpan nestedSpan(LogSpan parentSpan);

  /**
   * Returns a span nested in the current span, or a root span when no span is current. The caller
   * closes the returned span (see {@link #nestedSpan(DLogContext)}).
   */
  @Nonnull
  LogSpan newSpan();

  /**
   * Returns a span that is initialized from the given context. The caller closes the returned span
   * (see {@link #nestedSpan(DLogContext)}).
   *
   * @param context context from which the span is initialized
   */
  @Nonnull
  LogSpan spanFromContext(DLogContext context);

  /**
   * Creates and returns a new root span, even when another span is current. The caller closes the
   * returned span (see {@link #nestedSpan(DLogContext)}).
   */
  @Nonnull
  LogSpan rootSpan();

  LoggerContextPropagator getLoggerContextPropagator();

  DLogContextFactory getdLogContextFactory();

  /**
   * Returns the current span.
   *
   * @throws IllegalStateException if no span is currently initialized
   */
  @Nonnull
  LogSpan get();
}
