package org.dlog.client.appender.logback;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import com.google.common.base.Preconditions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.dlog.client.appender.api.LogEventDataAdapter;
import org.dlog.client.appender.impl.StackTraceRows;
import org.dlog.client.code.api.DLogContextKeys;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.StackTraceRow;

/** Adapts a Logback {@link ILoggingEvent} into the transport-neutral event representation. */
public class LogEventDataAdapterLogbackImpl implements LogEventDataAdapter {
  public static final ExceptionDescription[] EXCEPTION_DESCRIPTION_ARRAY_TYPE =
      new ExceptionDescription[0];

  private final ILoggingEvent logEvent;
  private final Map<String, String> mdcPropertyMap;

  public LogEventDataAdapterLogbackImpl(ILoggingEvent logEvent) {
    Preconditions.checkNotNull(logEvent, "logEvent required");
    this.logEvent = logEvent;
    this.mdcPropertyMap = logEvent.getMDCPropertyMap();
  }

  @Override
  public long getTimeStamp() {
    return logEvent.getTimeStamp();
  }

  @Override
  public String getSeverity() {
    return logEvent.getLevel().toString();
  }

  @Override
  public String getTraceId() {
    return mdcPropertyMap.get(DLogContextKeys.DLOG_TRACE_ID);
  }

  @Override
  public String getParentSpanId() {
    return mdcPropertyMap.get(DLogContextKeys.DLOG_PARENT_SPAN_ID);
  }

  @Override
  public String getSpanId() {
    return mdcPropertyMap.get(DLogContextKeys.DLOG_SPAN_ID);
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
    return mdcPropertyMap.get(DLogContextKeys.DLOG_ACTION);
  }

  @Override
  public String getUser() {
    return mdcPropertyMap.get(DLogContextKeys.DLOG_USER);
  }

  @Override
  public String getIp() {
    return mdcPropertyMap.get(DLogContextKeys.DLOG_IP);
  }

  @Override
  public String getTenantId() {
    return mdcPropertyMap.get(DLogContextKeys.DLOG_TENANT_ID);
  }

  @Override
  public String getMessage() {
    return logEvent.getFormattedMessage();
  }

  @Override
  public ExceptionDescription[] getExceptionsChain() {
    IThrowableProxy thrown = logEvent.getThrowableProxy();
    if (thrown == null) {
      return null;
    }

    List<ExceptionDescription> ret = new ArrayList<>();
    while (thrown != null) {
      ExceptionDescription exc = new ExceptionDescription();
      exc.setExceptionClass(thrown.getClassName());
      exc.setMessage(thrown.getMessage());
      exc.setStackTrace(buildStackTrace(thrown.getStackTraceElementProxyArray()));
      ret.add(exc);

      // x.
      thrown = thrown.getCause();
    }

    return ret.toArray(EXCEPTION_DESCRIPTION_ARRAY_TYPE);
  }

  private StackTraceRow[] buildStackTrace(StackTraceElementProxy[] stackTrace) {
    if (stackTrace == null) {
      return StackTraceRows.STACK_TRACE_ROW_ARRAY_TYPE;
    }

    List<StackTraceElement> frames = new ArrayList<>(stackTrace.length);
    for (StackTraceElementProxy el : stackTrace) {
      StackTraceElement stackTraceElement = el.getStackTraceElement();
      if (stackTraceElement != null) {
        frames.add(stackTraceElement);
      }
    }
    return StackTraceRows.fromJavaStackTrace(frames.toArray(StackTraceElement[]::new));
  }
}
