package org.dlog.webapp.traces;

import com.google.common.base.Preconditions;
import java.io.PrintWriter;
import java.io.StringWriter;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.StackTraceRow;

/**
 * Formats exceptions the way Java prints a stack trace. An exception starts with its title on a
 * line of its own, and its frames follow one per line, indented and starting with {@code "at "}.
 * Every exception of a chain after the first one is the cause of the exception before it, and its
 * title says so.
 *
 * <p>A whole chain is written straight to the {@link PrintWriterWrapper} of a raw page. The title
 * and the frames of one exception are also built as text, which the events endpoint serves.
 */
public final class StackTraceFormat {
  private static final String CAUSED_BY = "Caused by: ";
  private static final String FRAME_PREFIX = "    at ";

  private StackTraceFormat() {}

  /**
   * Writes the exceptions chain of an event to the given text the way Java prints a stack trace.
   * Every exception is written as its title on a line of its own, followed by its frames.
   *
   * @param exceptionsChain the exceptions of an event, each one followed by its cause. {@code null}
   *     writes nothing, and a {@code null} exception is left out.
   * @param out text the chain is written to
   */
  public static void writeChain(ExceptionDescription[] exceptionsChain, PrintWriterWrapper out) {
    Preconditions.checkNotNull(out, "out must not be null");
    if (exceptionsChain == null) {
      return;
    }
    for (int i = 0; i < exceptionsChain.length; i++) {
      ExceptionDescription exception = exceptionsChain[i];
      if (exception != null) {
        writeTitle(exception, i > 0, out);
        out.println();
        writeFrames(exception.getStackTrace(), out);
      }
    }
  }

  /**
   * Builds the first line of an exception the way Java prints it.
   *
   * @param exception the exception
   * @param causedBy tells whether the exception is the cause of another exception
   * @return the line {@link #writeChain} starts an exception with. The line starts with {@code
   *     "Caused by: "} when the exception is the cause of another one, and it holds the class name,
   *     a colon and the message of the exception. A missing class name or message is left out.
   */
  public static String formatTitle(ExceptionDescription exception, boolean causedBy) {
    Preconditions.checkNotNull(exception, "exception must not be null");
    StringWriter target = new StringWriter();
    writeTitle(exception, causedBy, new PrintWriterWrapper(new PrintWriter(target)));
    return target.toString();
  }

  /**
   * Builds the frames of one stack trace the way Java prints them.
   *
   * @param stackTrace the frames of one stack trace, the innermost call first. {@code null} yields
   *     an empty text, and a {@code null} frame is left out.
   * @return the lines {@link #writeChain} writes for the frames of an exception. Every frame is on
   *     a line of its own, indented and starting with {@code "at "}, and every line is ended with a
   *     line break.
   */
  public static String formatFrames(StackTraceRow[] stackTrace) {
    StringWriter target = new StringWriter();
    writeFrames(stackTrace, new PrintWriterWrapper(new PrintWriter(target)));
    return target.toString();
  }

  private static void writeTitle(
      ExceptionDescription exception, boolean causedBy, PrintWriterWrapper out) {
    if (causedBy) {
      out.print(CAUSED_BY);
    }
    out.print(exception.getExceptionClass());
    out.print(": ");
    out.print(exception.getMessage());
  }

  private static void writeFrames(StackTraceRow[] stackTrace, PrintWriterWrapper out) {
    if (stackTrace == null) {
      return;
    }
    for (StackTraceRow row : stackTrace) {
      if (row != null) {
        out.print(FRAME_PREFIX);
        out.print(row.toString());
        out.println();
      }
    }
  }
}
