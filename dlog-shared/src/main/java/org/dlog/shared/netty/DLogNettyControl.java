package org.dlog.shared.netty;

import org.dlog.shared.dto.LogEventData;

public final class DLogNettyControl {
  public static final String AUTH_OK = "__dlog_auth_ok";
  public static final String AUTH_FAILED = "__dlog_auth_failed";
  public static final String PING = "__dlog_ping";
  public static final String PONG = "__dlog_pong";

  private DLogNettyControl() {}

  public static LogEventData message(String action) {
    LogEventData message = new LogEventData();
    message.setAction(action);
    return message;
  }

  public static boolean is(LogEventData message, String action) {
    return message != null && action.equals(message.getAction());
  }
}
