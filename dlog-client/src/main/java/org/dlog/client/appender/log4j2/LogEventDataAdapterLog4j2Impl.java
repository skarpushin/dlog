package org.dlog.client.appender.log4j2;

import com.google.common.base.Preconditions;
import java.util.ArrayList;
import java.util.List;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.util.ReadOnlyStringMap;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.code.log4j2.LoggerContextPropagatorLog4j2Impl;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.StackTraceRow;

public class LogEventDataAdapterLog4j2Impl implements LogEventDataAdapter {
  public static final StackTraceRow[] STACK_TRACE_ROW_ARRAY_TYPE = new StackTraceRow[0];
  public static final ExceptionDescription[] EXCEPTION_DESCRIPTION_ARRAY_TYPE =
      new ExceptionDescription[0];

  private final LogEvent logEvent;
  private final ReadOnlyStringMap contextData;

  public LogEventDataAdapterLog4j2Impl(LogEvent logEvent) {
    Preconditions.checkNotNull(logEvent, "logEvent required");
    this.logEvent = logEvent;
    this.contextData = logEvent.getContextData();
  }

  @Override
  public long getTimeStamp() {
    return logEvent.getTimeMillis();
  }

  @Override
  public String getSeverity() {
    return logEvent.getLevel().toString();
  }

  @Override
  public String getTraceId() {
    return contextData.getValue(LoggerContextPropagatorLog4j2Impl.DLOG_TRACE_ID);
  }

  @Override
  public String getParentSpanId() {
    return contextData.getValue(LoggerContextPropagatorLog4j2Impl.DLOG_PARENT_SPAN_ID);
  }

  @Override
  public String getSpanId() {
    return contextData.getValue(LoggerContextPropagatorLog4j2Impl.DLOG_SPAN_ID);
  }

  @Override
  public String getThread() {
    return logEvent.getThreadName();
  }

  @Override
  public String getLoggerName() {
    return logEvent.getLoggerName();
  }

  @Override
  public String getAction() {
    return contextData.getValue(LoggerContextPropagatorLog4j2Impl.DLOG_ACTION);
  }

  @Override
  public String getUser() {
    return contextData.getValue(LoggerContextPropagatorLog4j2Impl.DLOG_USER);
  }

  @Override
  public String getIp() {
    return contextData.getValue(LoggerContextPropagatorLog4j2Impl.DLOG_IP);
  }

  @Override
  public String getMessage() {
    return logEvent.getMessage().getFormattedMessage();
  }

  @Override
  public ExceptionDescription[] getExceptionsChain() {
    Throwable thrown = logEvent.getThrown();
    if (thrown == null) {
      return null;
    }

    List<ExceptionDescription> ret = new ArrayList<>();
    while (thrown != null) {
      ExceptionDescription exc = new ExceptionDescription();
      exc.setExceptionClass(thrown.getClass().getName());
      exc.setMessage(thrown.getMessage());
      exc.setStackTrace(buildStackTrace(thrown.getStackTrace()));
      ret.add(exc);

      // x.
      thrown = thrown.getCause();
    }

    return ret.toArray(EXCEPTION_DESCRIPTION_ARRAY_TYPE);
  }

  private StackTraceRow[] buildStackTrace(StackTraceElement[] stackTrace) {
    List<StackTraceRow> ret = new ArrayList<>();
    for (StackTraceElement el : stackTrace) {
      StackTraceRow row = new StackTraceRow();
      row.setClassName(el.getClassName());
      row.setMethodName(el.getMethodName());
      row.setFileName(el.getFileName());
      row.setLineNumber(el.getLineNumber());
      row.setModuleName(el.getModuleName());
      row.setModuleVersion(el.getModuleVersion());
      ret.add(row);
    }
    return ret.toArray(STACK_TRACE_ROW_ARRAY_TYPE);
  }
}
