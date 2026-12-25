package org.dlog.webapp.traces;

import java.time.ZoneId;

/**
 * Writes stored traces as plain text: a header for every span which takes part, then the log lines.
 * It is the format of the {@code raw} pages of the WebUI.
 */
public interface RawTraceRenderer {

  /**
   * Writes the headers of all spans of the trace, ordered by start time, and then every log line of
   * the trace.
   *
   * @param traceId id of the trace
   * @param out writer the text is written to
   * @param tz zone the timestamps are rendered in
   */
  void renderTrace(String traceId, PrintWriterWrapper out, ZoneId tz);

  /**
   * Writes the headers and the log lines of the span. When {@code recursive} is set, the child
   * spans of every level are written as well.
   *
   * @param spanId id of the span
   * @param recursive tells whether the child spans are written too
   * @param out writer the text is written to
   * @param tz zone the timestamps are rendered in
   */
  void renderSpan(String spanId, boolean recursive, PrintWriterWrapper out, ZoneId tz);
}
