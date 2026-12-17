package org.dlog.webapp.logs_persister;

import java.util.List;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.StackTraceRow;

/**
 * An exception of a trace event the way the UI gets it: the stored {@link ExceptionDescription}
 * with its stack trace filtered down to the own code frames. The server builds it when it serves
 * trace events for rendering, see {@link TraceEventsEnricher}. It belongs to the Web UI only and is
 * not part of the client API: clients send {@link ExceptionDescription}, which stays free of it.
 *
 * <p>The filtered stack trace is set only when the filter leaves something out: an exception of own
 * code frames only, or without any, is served without one, as it has no second view to toggle to.
 */
public final class TraceEventException extends ExceptionDescription {
  private StackTraceRow[] filteredStackTrace;

  private TraceEventException() {}

  /**
   * @param stored the exception as stored
   * @param ownCodeFrames its own code frames, see {@link
   *     ExceptionHashCalculator#findOwnCodeFrames(ExceptionDescription, List)}
   * @return the exception to serve, {@code null} when {@code stored} is {@code null}
   */
  public static TraceEventException served(
      ExceptionDescription stored, List<StackTraceRow> ownCodeFrames) {
    if (stored == null) {
      return null;
    }
    TraceEventException ret = new TraceEventException();
    ret.setExceptionClass(stored.getExceptionClass());
    ret.setMessage(stored.getMessage());
    ret.setStackTrace(stored.getStackTrace());
    if (!ownCodeFrames.isEmpty() && ownCodeFrames.size() < stored.getStackTrace().length) {
      ret.filteredStackTrace = ownCodeFrames.toArray(new StackTraceRow[0]);
    }
    return ret;
  }

  /**
   * @return the own code frames of the stack trace; {@code null} when nothing was filtered out
   */
  public StackTraceRow[] getFilteredStackTrace() {
    return filteredStackTrace;
  }
}
