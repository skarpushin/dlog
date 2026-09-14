package org.dlog.shared.dto;

import java.io.Serializable;

public class ExceptionDescription implements Serializable {
  private String exceptionClass;
  private String message;
  private StackTraceRow[] stackTrace;

  public String getExceptionClass() {
    return exceptionClass;
  }

  public void setExceptionClass(String exceptionClass) {
    this.exceptionClass = exceptionClass;
  }

  public String getMessage() {
    return message;
  }

  public void setMessage(String message) {
    this.message = message;
  }

  public StackTraceRow[] getStackTrace() {
    return stackTrace;
  }

  public void setStackTrace(StackTraceRow[] stackTrace) {
    this.stackTrace = stackTrace;
  }
}
