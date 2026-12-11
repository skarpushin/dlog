package org.dlog.client.code.api;

/**
 * Keys used to propagate DLog context through the SLF4J MDC. Because the propagation happens at the
 * SLF4J level, the very same keys land in the MDC of whichever backend is configured (Log4j2,
 * Logback, ...), so every backend adapter reads context from its own event using these constants.
 */
public final class DLogContextKeys {
  public static final String DLOG_TRACE_ID = "DLOG_TRACE_ID";
  public static final String DLOG_PARENT_SPAN_ID = "DLOG_PARENT_SPAN_ID";
  public static final String DLOG_SPAN_ID = "DLOG_SPAN_ID";
  public static final String DLOG_ACTION = "DLOG_ACTION";
  public static final String DLOG_IP = "DLOG_IP";
  public static final String DLOG_USER = "DLOG_USER";
  public static final String DLOG_TENANT_ID = "DLOG_TENANT_ID";

  private DLogContextKeys() {}
}
