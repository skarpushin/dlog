package org.dlog.client.code.api;

import java.util.function.Function;
import org.dlog.client.code.dto.DLogContext;

public interface LoggerContextPropagator extends DLogInsightsLogger {

  /**
   * Push DLog context into logging context, i.e. MDC
   *
   * @return loggingContextSnapshot that later will be used within {@link #pop(Object)} method
   */
  Object push(DLogContext context);

  void pop(Object loggingContextSnapshot);

  /**
   * @param valueResolver a function that can be used to resolve value by key
   * @return true if traceId was resolved
   */
  boolean hasTraceId(Function<String, String> valueResolver);
}
