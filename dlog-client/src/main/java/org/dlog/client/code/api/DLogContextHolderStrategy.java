package org.dlog.client.code.api;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import org.dlog.client.code.dto.DLogContext;

public interface DLogContextHolderStrategy {

  /**
   * @return Current span or new span if no current span available
   */
  @Nonnull
  LogSpan getOrCreate();

  /**
   * @return Current span or null if no current span is available
   */
  @Nullable
  LogSpan getIfPresent();

  /**
   * You must close this span once you've done. Best use it together with try-with-resources
   *
   * <p>You must close this span once you've done. Best use it together with try-with-resources
   *
   * @return a new span that is child to provided context
   * @throws IllegalArgumentException in case argument is invalid
   */
  @Nonnull
  LogSpan nestedSpan(DLogContext parentContext);

  /**
   * You must close this span once you've done. Best use it together with try-with-resources
   *
   * <p>You must close this span once you've done. Best use it together with try-with-resources
   *
   * @return a new span that is child to provided context
   * @throws IllegalArgumentException in case argument is invalid
   */
  @Nonnull
  LogSpan nestedSpan(LogSpan parentSpan);

  /**
   * You must close this span once you've done. Best use it together with try-with-resources
   *
   * @return Nested span if current span is available (see {@link #getIfPresent()}). Or root span if
   *     no current span is available right now.
   */
  @Nonnull
  LogSpan newSpan();

  /**
   * You must close this span once you've done. Best use it together with try-with-resources
   *
   * @return a new span that is initialized from provided context
   */
  @Nonnull
  LogSpan spanFromContext(DLogContext context);

  /**
   * You must close this span once you've done. Best use it together with try-with-resources
   *
   * @return a new root span (even if there is already some span available this will create totally
   *     new span)
   */
  @Nonnull
  LogSpan rootSpan();

  LoggerContextPropagator getLoggerContextPropagator();

  DLogContextFactory getdLogContextFactory();

  /**
   * @return Current span
   * @throws IllegalStateException if no span is currently initialized
   */
  @Nonnull
  LogSpan get();
}
