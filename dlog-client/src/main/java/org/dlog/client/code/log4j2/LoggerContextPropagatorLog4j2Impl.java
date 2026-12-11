package org.dlog.client.code.log4j2;

import com.google.common.base.Preconditions;
import java.util.Map;
import java.util.function.Function;
import org.dlog.client.code.api.DLogContextKeys;
import org.dlog.client.code.api.LoggerContextPropagator;
import org.dlog.client.code.dto.DLogContext;
import org.slf4j.MDC;

/** Writes DLog context into the SLF4J MDC, which works for any SLF4J backend (Log4j2, Logback). */
public class LoggerContextPropagatorLog4j2Impl implements LoggerContextPropagator {
  public static final String DLOG_TRACE_ID = DLogContextKeys.DLOG_TRACE_ID;
  public static final String DLOG_PARENT_SPAN_ID = DLogContextKeys.DLOG_PARENT_SPAN_ID;
  public static final String DLOG_SPAN_ID = DLogContextKeys.DLOG_SPAN_ID;
  public static final String DLOG_ACTION = DLogContextKeys.DLOG_ACTION;
  public static final String DLOG_IP = DLogContextKeys.DLOG_IP;
  public static final String DLOG_USER = DLogContextKeys.DLOG_USER;
  public static final String DLOG_TENANT_ID = DLogContextKeys.DLOG_TENANT_ID;

  @Override
  public Object push(DLogContext context) {
    Map<String, String> loggingContextSnapshot = MDC.getCopyOfContextMap();
    MDC.put(DLogContextKeys.DLOG_TRACE_ID, context.getTraceId());
    MDC.put(DLogContextKeys.DLOG_PARENT_SPAN_ID, context.getParentSpanId());
    MDC.put(DLogContextKeys.DLOG_SPAN_ID, context.getSpanId());
    return loggingContextSnapshot;
  }

  @SuppressWarnings("unchecked")
  @Override
  public void pop(Object loggingContextSnapshot) {
    Preconditions.checkArgument(
        loggingContextSnapshot == null || loggingContextSnapshot instanceof Map,
        "loggingContextSnapshot must be of type Map");
    MDC.remove(DLogContextKeys.DLOG_TRACE_ID);
    MDC.remove(DLogContextKeys.DLOG_PARENT_SPAN_ID);
    MDC.remove(DLogContextKeys.DLOG_SPAN_ID);

    MDC.remove(DLogContextKeys.DLOG_ACTION);
    MDC.remove(DLogContextKeys.DLOG_IP);
    MDC.remove(DLogContextKeys.DLOG_USER);
    MDC.remove(DLogContextKeys.DLOG_TENANT_ID);
    if (loggingContextSnapshot != null) {
      MDC.setContextMap((Map<String, String>) loggingContextSnapshot);
    }
  }

  @Override
  public boolean hasTraceId(Function<String, String> valueResolver) {
    return valueResolver.apply(DLogContextKeys.DLOG_TRACE_ID) != null;
  }

  @Override
  public void setAction(String action) {
    MDC.put(DLogContextKeys.DLOG_ACTION, action);
  }

  @Override
  public void setUser(String user) {
    MDC.put(DLogContextKeys.DLOG_USER, user);
  }

  @Override
  public void setIP(String ip) {
    MDC.put(DLogContextKeys.DLOG_IP, ip);
  }

  @Override
  public void setTenantId(String tenantId) {
    MDC.put(DLogContextKeys.DLOG_TENANT_ID, tenantId);
  }
}
