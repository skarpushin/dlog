package org.dlog.client.appender.log4j2;

import com.google.common.base.Preconditions;
import java.util.ArrayList;
import java.util.List;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.util.ReadOnlyStringMap;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.appender.impl.StackTraceRows;
import org.dlog.client.code.api.DLogContextKeys;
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
    return contextData.getValue(DLogContextKeys.DLOG_TRACE_ID);
  }

  @Override
  public String getParentSpanId() {
    return contextData.getValue(DLogContextKeys.DLOG_PARENT_SPAN_ID);
  }

  @Override
  public String getSpanId() {
    return contextData.getValue(DLogContextKeys.DLOG_SPAN_ID);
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
    return contextData.getValue(DLogContextKeys.DLOG_ACTION);
  }

  @Override
  public String getUser() {
    return contextData.getValue(DLogContextKeys.DLOG_USER);
  }

  @Override
  public String getIp() {
    return contextData.getValue(DLogContextKeys.DLOG_IP);
  }

  @Override
  public String getTenantId() {
    return contextData.getValue(DLogContextKeys.DLOG_TENANT_ID);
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
      exc.setStackTrace(StackTraceRows.fromJavaStackTrace(thrown.getStackTrace()));
      ret.add(exc);

      // x.
      thrown = thrown.getCause();
    }

    return ret.toArray(EXCEPTION_DESCRIPTION_ARRAY_TYPE);
  }
}
