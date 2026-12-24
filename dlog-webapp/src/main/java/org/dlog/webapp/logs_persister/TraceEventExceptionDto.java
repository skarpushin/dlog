package org.dlog.webapp.logs_persister;

import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.StackTraceRow;

/**
 * Represents an exception of a trace event the way the UI gets it, i.e. the stored {@link
 * ExceptionDescription} with its stack trace filtered down to the own code frames. The server
 * builds it when it serves trace events for rendering, see {@link TraceEventsEnricher}. It belongs
 * to the Web UI only and is not part of the client API; clients send {@link ExceptionDescription},
 * which stays free of it.
 *
 * <p>The filtered stack trace is set only when the filter leaves something out; an exception of own
 * code frames only, or without any, is served without one, as it has no second view to toggle to.
 */
public final class TraceEventExceptionDto extends ExceptionDescription {
  /** Holds the own code frames of the stack trace; {@code null} when nothing was filtered out. */
  private StackTraceRow[] filteredStackTrace;

  public StackTraceRow[] getFilteredStackTrace() {
    return filteredStackTrace;
  }

  public void setFilteredStackTrace(StackTraceRow[] filteredStackTrace) {
    this.filteredStackTrace = filteredStackTrace;
  }
}
