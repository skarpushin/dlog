package org.dlog.client.code.log4j2;

import com.google.common.base.Preconditions;
import java.util.Map;
import java.util.function.Function;
import org.dlog.client.code.api.LoggerContextPropagator;
import org.dlog.client.code.dto.DLogContext;
import org.slf4j.MDC;

public class LoggerContextPropagatorLog4j2Impl implements LoggerContextPropagator {
  public static final String DLOG_TRACE_ID = "DLOG_TRACE_ID";
  public static final String DLOG_PARENT_SPAN_ID = "DLOG_PARENT_SPAN_ID";
  public static final String DLOG_SPAN_ID = "DLOG_SPAN_ID";
  public static final String DLOG_ACTION = "DLOG_ACTION";
  public static final String DLOG_IP = "DLOG_IP";
  public static final String DLOG_USER = "DLOG_USER";

  @Override
  public Object push(DLogContext context) {
    Map<String, String> loggingContextSnapshot = MDC.getCopyOfContextMap();
    MDC.put(DLOG_TRACE_ID, context.getTraceId());
    MDC.put(DLOG_PARENT_SPAN_ID, context.getParentSpanId());
    MDC.put(DLOG_SPAN_ID, context.getSpanId());
    return loggingContextSnapshot;
  }

  @SuppressWarnings("unchecked")
  @Override
  public void pop(Object loggingContextSnapshot) {
    Preconditions.checkArgument(
        loggingContextSnapshot == null || loggingContextSnapshot instanceof Map,
        "loggingContextSnapshot must be of type Map");
    MDC.remove(DLOG_TRACE_ID);
    MDC.remove(DLOG_PARENT_SPAN_ID);
    MDC.remove(DLOG_SPAN_ID);

    MDC.remove(DLOG_ACTION);
    MDC.remove(DLOG_IP);
    MDC.remove(DLOG_USER);
    if (loggingContextSnapshot != null) {
      MDC.setContextMap((Map<String, String>) loggingContextSnapshot);
    }
  }

  @Override
  public boolean hasTraceId(Function<String, String> valueResolver) {
    return valueResolver.apply(DLOG_TRACE_ID) != null;
  }

  @Override
  public void setAction(String action) {
    MDC.put(DLOG_ACTION, action);
  }

  @Override
  public void setUser(String user) {
    MDC.put(DLOG_USER, user);
  }

  @Override
  public void setIP(String ip) {
    MDC.put(DLOG_IP, ip);
  }
}
