package org.dlog.client.appender.api;

import org.dlog.shared.dto.ExceptionDescription;

public interface LogEventDataAdapter {
  long getTimeStamp();

  String getSeverity();

  String getTraceId();

  String getSpanId();

  String getParentSpanId();

  String getThread();

  String getLoggerName();

  String getAction();

  String getUser();

  String getIp();

  String getTenantId();

  String getMessage();

  ExceptionDescription[] getExceptionsChain();
}
