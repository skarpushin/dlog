package org.dlog.client.appender.impl;

import java.util.ArrayList;
import java.util.List;
import org.dlog.shared.dto.StackTraceRow;

/**
 * Converts Java stack traces into the wire representation, shared by every logging backend adapter
 * (Log4j2, Logback, ...) so exceptions look the same on the server side no matter which appender
 * captured them.
 */
public final class StackTraceRows {
  public static final StackTraceRow[] STACK_TRACE_ROW_ARRAY_TYPE = new StackTraceRow[0];

  private StackTraceRows() {}

  /**
   * Converts Java stack trace frames into wire stack trace rows.
   *
   * @param stackTrace Java stack trace frames, in call order
   * @return wire stack trace rows mirroring the given frames
   */
  public static StackTraceRow[] fromJavaStackTrace(StackTraceElement[] stackTrace) {
    List<StackTraceRow> ret = new ArrayList<>();
    for (StackTraceElement el : stackTrace) {
      StackTraceRow row = new StackTraceRow();
      row.setClassName(el.getClassName());
      row.setMethodName(el.getMethodName());
      row.setFileName(el.getFileName());
      row.setLineNumber(el.getLineNumber());
      row.setModuleName(el.getModuleName());
      row.setModuleVersion(el.getModuleVersion());
      ret.add(row);
    }
    return ret.toArray(STACK_TRACE_ROW_ARRAY_TYPE);
  }
}
