package org.dlog.resilience;

import org.dlog.shared.netty.ExceptionUtils;

/**
 * Reports exceptions on the standard error stream, on one line each, with the messages of their
 * whole cause chain. The tool reports every other outcome through its reference file and the
 * standard output, so an exception is reported here, by the code which caught it.
 */
public final class ErrorReports {
  private ErrorReports() {}

  /**
   * Prints the message followed by the class and the message of the exception and of every
   * exception below it. A stack trace is not printed: a run against a server which is not reachable
   * fails every operation of the same kind, and the stack traces of such failures would bury the
   * summary of the run.
   */
  public static void print(String message, Throwable exception) {
    System.err.println(message + ": " + ExceptionUtils.getAllMessagesRaw(exception));
  }
}
