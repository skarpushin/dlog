package org.dlog.webapp.traces;

import java.io.PrintWriter;

/**
 * Writes the plain text of a trace. A text which is missing is left out instead of being written as
 * {@code "null"}: a log line without a logger name or a span without a user must not show a
 * placeholder. Everything else is written through the writer of the response.
 */
public final class RawTraceText {
  private final PrintWriter out;

  public RawTraceText(PrintWriter out) {
    this.out = out;
  }

  /** Writes the text, or nothing when it is missing. */
  public RawTraceText print(String text) {
    if (text != null) {
      out.print(text);
    }
    return this;
  }

  /** Ends the current line. */
  public RawTraceText println() {
    out.println();
    return this;
  }

  /** Writes the text and ends the line, or only ends the line when the text is missing. */
  public RawTraceText println(String text) {
    print(text);
    return println();
  }

  /** Writes the formatted text. */
  public RawTraceText printf(String format, Object... args) {
    out.printf(format, args);
    return this;
  }
}
