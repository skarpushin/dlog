package org.dlog.webapp.traces_index;

import com.google.common.base.Preconditions;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.springframework.util.StringUtils;

/**
 * The text a log-contents search looks for, prepared for the checks a stored line has to pass: a
 * cheap one against the raw text of the line and the exact one against the fields of its event.
 */
public final class LogSearchText {

  /** Deserializes the lines whose raw text may contain the text. */
  private static final Gson gson = new GsonBuilder().create();

  private final String textLower;
  private final String jsonEscapedTextLower;

  public LogSearchText(String text) {
    Preconditions.checkArgument(StringUtils.hasText(text), "text must have text: " + text);
    this.textLower = text.toLowerCase();
    this.jsonEscapedTextLower = jsonEscapedFormOf(textLower);
  }

  /**
   * Tells whether the stored line can contain the text in one of its fields. The line is written as
   * JSON, where some characters of a field are escaped, so a field contains the text when the line
   * contains the text or its JSON-escaped form, ignoring case.
   *
   * @param storedLine the stored line of one event
   */
  public boolean mayBeIn(String storedLine) {
    String storedLineLower = storedLine.toLowerCase();
    return storedLineLower.contains(textLower) || storedLineLower.contains(jsonEscapedTextLower);
  }

  /**
   * Returns the event of the stored line when one of its fields contains the text, and {@code null}
   * when none does.
   *
   * @param storedLine the stored line of one event
   * @return the event when the line contains the text, {@code null} otherwise
   * @throws com.google.gson.JsonParseException when the line is not the JSON of an event
   */
  public LogEventData findEventIn(String storedLine) {
    LogEventData event = gson.fromJson(storedLine, LogEventData.class);
    return event != null && isIn(event) ? event : null;
  }

  /**
   * Tells whether the event contains the text in its message, or in the class, the message or a
   * stack trace row of one of its exceptions, ignoring case.
   *
   * @param event the event to check; must not be {@code null}
   */
  public boolean isIn(LogEventData event) {
    Preconditions.checkArgument(event != null, "event must not be null");
    String msg = event.getMessage();
    if (msg != null && msg.toLowerCase().contains(textLower)) {
      return true;
    }
    ExceptionDescription[] exceptionsChain = event.getExceptionsChain();
    if (exceptionsChain == null) {
      return false;
    }
    for (ExceptionDescription exception : exceptionsChain) {
      if (exceptionContains(exception)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns the text the way the storage writes it inside a JSON string. The storage serializes
   * with a {@code Gson} created by the plain builder, so the same one is used here.
   */
  private static String jsonEscapedFormOf(String textLower) {
    String json = gson.toJson(textLower);
    return json.substring(1, json.length() - 1);
  }

  /**
   * Tells whether the class, the message or a stack trace row of the exception contains the text.
   */
  private boolean exceptionContains(ExceptionDescription exception) {
    String exClass = exception.getExceptionClass();
    if (exClass != null && exClass.toLowerCase().contains(textLower)) {
      return true;
    }
    String exMsg = exception.getMessage();
    if (exMsg != null && exMsg.toLowerCase().contains(textLower)) {
      return true;
    }
    StackTraceRow[] stack = exception.getStackTrace();
    if (stack == null) {
      return false;
    }
    for (StackTraceRow row : stack) {
      String rowStr = row == null ? null : row.toString();
      if (rowStr != null && rowStr.toLowerCase().contains(textLower)) {
        return true;
      }
    }
    return false;
  }
}
