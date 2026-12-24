package org.dlog.client.code.api;

import java.util.function.Function;
import org.dlog.client.code.dto.DLogContext;

public interface LoggerContextPropagator extends DLogInsightsLogger {

  /**
   * Pushes the DLog context into the logging context, such as the MDC, and returns a snapshot that
   * {@link #pop(Object)} restores.
   */
  Object push(DLogContext context);

  void pop(Object loggingContextSnapshot);

  /**
   * Reports whether a trace ID is present.
   *
   * @param valueResolver a function that resolves a value by key
   * @return {@code true} when a trace ID is found
   */
  boolean hasTraceId(Function<String, String> valueResolver);
}
