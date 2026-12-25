package org.dlog.webapp.logs_persister;

import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.webapp.traces.StackTraceFormat;

/**
 * Represents an exception of a trace event the way the UI gets it. Next to the class name and the
 * message of the stored {@link ExceptionDescription}, it carries the title of the exception, its
 * stack trace and, when the own code filter leaves frames out, the stack trace filtered down to the
 * own code frames. The server formats all three the way Java prints a stack trace, see {@link
 * StackTraceFormat}, when it serves trace events for rendering, see {@link TraceEventsEnricher}.
 * The frames are served as text only, so {@link #getStackTrace()} is {@code null}.
 *
 * <p>An exception of own code frames only, or without any, is served without the filtered stack
 * trace, as it has no second view to toggle to.
 *
 * <p>The class belongs to the Web UI only and is not part of the client API; clients send {@link
 * ExceptionDescription}, which stays free of it.
 */
public final class TraceEventExceptionDto extends ExceptionDescription {
  private String title;
  private String stackTraceText;
  private String filteredStackTraceText;

  public String getTitle() {
    return title;
  }

  public void setTitle(String title) {
    this.title = title;
  }

  public String getStackTraceText() {
    return stackTraceText;
  }

  public void setStackTraceText(String stackTraceText) {
    this.stackTraceText = stackTraceText;
  }

  public String getFilteredStackTraceText() {
    return filteredStackTraceText;
  }

  public void setFilteredStackTraceText(String filteredStackTraceText) {
    this.filteredStackTraceText = filteredStackTraceText;
  }
}
