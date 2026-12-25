package org.dlog.webapp.traces;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.function.Consumer;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.StackTraceRow;
import org.junit.jupiter.api.Test;

class StackTraceFormatTest {

  /**
   * A chain is written the way Java prints a stack trace. The first exception is the one thrown,
   * and every exception after it is the cause of the one before it and says so.
   */
  @Test
  void writesAChainOfExceptionsTheWayJavaPrintsAStackTrace() {
    // GIVEN
    ExceptionDescription[] exceptionsChain = chainOfThrownCauseAndRootCause();

    // WHEN
    String ret = written(out -> StackTraceFormat.writeChain(exceptionsChain, out));

    // THEN
    assertEquals(
        "java.lang.RuntimeException: could not load the document\n"
            + "    at com.acme.DocumentLoader.load(DocumentLoader.java:45)\n"
            + "    at lib.Dispatcher.dispatch(Dispatcher.java:31)\n"
            + "Caused by: java.io.IOException: file is missing\n"
            + "    at lib.FileSource.read(FileSource.java:88)\n"
            + "Caused by: java.io.EOFException: \n"
            + "    at lib.FileSource.read(Unknown source)\n"
            + "    at lib.FileSource.available(Native method)\n",
        ret);
  }

  /** A missing chain, or one without exceptions, writes nothing. */
  @Test
  void writesAMissingOrEmptyChainAsNothing() {
    // GIVEN
    ExceptionDescription[] noExceptions = {};

    // WHEN
    String missing = written(out -> StackTraceFormat.writeChain(null, out));
    String empty = written(out -> StackTraceFormat.writeChain(noExceptions, out));

    // THEN
    assertEquals("", missing);
    assertEquals("", empty);
  }

  /** A {@code null} exception of a chain is left out, and the exception after it is a cause. */
  @Test
  void leavesANullExceptionOfAChainOut() {
    // GIVEN
    ExceptionDescription[] exceptionsChain = {
      null,
      exception(
          "java.io.IOException", "no file", frame("lib.FileSource", "read", "FileSource.java", 88))
    };

    // WHEN
    String ret = written(out -> StackTraceFormat.writeChain(exceptionsChain, out));

    // THEN
    assertEquals(
        "Caused by: java.io.IOException: no file\n    at lib.FileSource.read(FileSource.java:88)\n",
        ret);
  }

  /**
   * The title of a cause is preceded by "Caused by: "; a missing class name or message is left out.
   */
  @Test
  void buildsTheTitleOfAnException() {
    // GIVEN
    ExceptionDescription thrown =
        exception("java.lang.RuntimeException", "could not load the document");
    ExceptionDescription cause = exception("java.io.IOException", "file is missing");

    // WHEN
    String titleOfThrown = StackTraceFormat.formatTitle(thrown, false);
    String titleOfCause = StackTraceFormat.formatTitle(cause, true);

    // THEN
    assertEquals("java.lang.RuntimeException: could not load the document", titleOfThrown);
    assertEquals("Caused by: java.io.IOException: file is missing", titleOfCause);
    assertEquals(
        "java.io.IOException: ",
        StackTraceFormat.formatTitle(exception("java.io.IOException", null), false));
    assertEquals(
        "Caused by: : no class", StackTraceFormat.formatTitle(exception(null, "no class"), true));
  }

  /** Every frame is on a line of its own, indented and starting with "at". */
  @Test
  void buildsTheFramesOfAStackTrace() {
    // GIVEN
    StackTraceRow[] stackTrace = {
      frame("com.acme.Foo", "bar", "Foo.java", 10), frame("lib.Boot", "boot", "Boot.java", 7)
    };

    // WHEN
    String ret = StackTraceFormat.formatFrames(stackTrace);

    // THEN
    assertEquals("    at com.acme.Foo.bar(Foo.java:10)\n    at lib.Boot.boot(Boot.java:7)\n", ret);
  }

  /** A missing stack trace, or one of a {@code null} frame only, is built as an empty text. */
  @Test
  void buildsAMissingStackTraceAsAnEmptyText() {
    // GIVEN
    StackTraceRow[] nullFrameOnly = {null};

    // WHEN
    String ofNullFrameOnly = StackTraceFormat.formatFrames(nullFrameOnly);

    // THEN
    assertEquals("", ofNullFrameOnly);
    assertEquals("", StackTraceFormat.formatFrames(null));
  }

  /** The text to write to, and the exception to build the title of, are required. */
  @Test
  void rejectsAMissingTextOrException() {
    // WHEN
    Exception noText =
        assertThrows(NullPointerException.class, () -> StackTraceFormat.writeChain(null, null));
    Exception noException =
        assertThrows(NullPointerException.class, () -> StackTraceFormat.formatTitle(null, false));

    // THEN
    assertEquals("out must not be null", noText.getMessage());
    assertEquals("exception must not be null", noException.getMessage());
  }

  /** The exception thrown, the exception it was thrown with, and that exception's cause. */
  private static ExceptionDescription[] chainOfThrownCauseAndRootCause() {
    return new ExceptionDescription[] {
      exception(
          "java.lang.RuntimeException",
          "could not load the document",
          frame("com.acme.DocumentLoader", "load", "DocumentLoader.java", 45),
          frame("lib.Dispatcher", "dispatch", "Dispatcher.java", 31)),
      exception(
          "java.io.IOException",
          "file is missing",
          frame("lib.FileSource", "read", "FileSource.java", 88)),
      exception(
          "java.io.EOFException",
          null,
          frame("lib.FileSource", "read", null, 0),
          frame("lib.FileSource", "available", "FileSource.java", -2))
    };
  }

  /** Returns what the writing writes to a raw trace text which keeps its text in memory. */
  private static String written(Consumer<PrintWriterWrapper> writing) {
    StringWriter target = new StringWriter();
    writing.accept(new PrintWriterWrapper(new PrintWriter(target)));
    return target.toString().replace("\r\n", "\n");
  }

  private static ExceptionDescription exception(
      String exceptionClass, String message, StackTraceRow... stackTrace) {
    ExceptionDescription ret = new ExceptionDescription();
    ret.setExceptionClass(exceptionClass);
    ret.setMessage(message);
    ret.setStackTrace(stackTrace);
    return ret;
  }

  private static StackTraceRow frame(
      String className, String methodName, String fileName, int lineNumber) {
    StackTraceRow ret = new StackTraceRow();
    ret.setClassName(className);
    ret.setMethodName(methodName);
    ret.setFileName(fileName);
    ret.setLineNumber(lineNumber);
    return ret;
  }
}
