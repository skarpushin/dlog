package org.dlog.shared.netty;

import org.dlog.shared.dto.LogEventData;

/**
 * Control messages of the protocol between the DLog client and the DLog server. A control message
 * is an ordinary {@link LogEventData} whose action carries the wire value of an {@link Action}.
 *
 * <p>The {@code String} constants and the methods taking a {@code String} are deprecated and kept
 * only because dlog-shared is a published API: code compiled against its earlier versions refers to
 * them.
 */
public final class DLogNettyControl {

  /**
   * Kind of a control message. The wire value is what the action field of the message carries on
   * the wire, so it must never change.
   */
  public enum Action {
    AUTH_OK("__dlog_auth_ok"),
    AUTH_FAILED("__dlog_auth_failed"),
    PING("__dlog_ping"),
    PONG("__dlog_pong");

    private final String wireValue;

    Action(String wireValue) {
      this.wireValue = wireValue;
    }

    /**
     * @return the value that the action field of the message carries on the wire
     */
    public String getWireValue() {
      return wireValue;
    }
  }

  /**
   * @deprecated use {@link Action#AUTH_OK} instead
   */
  @Deprecated public static final String AUTH_OK = Action.AUTH_OK.getWireValue();

  /**
   * @deprecated use {@link Action#AUTH_FAILED} instead
   */
  @Deprecated public static final String AUTH_FAILED = Action.AUTH_FAILED.getWireValue();

  /**
   * @deprecated use {@link Action#PING} instead
   */
  @Deprecated public static final String PING = Action.PING.getWireValue();

  /**
   * @deprecated use {@link Action#PONG} instead
   */
  @Deprecated public static final String PONG = Action.PONG.getWireValue();

  private DLogNettyControl() {}

  /**
   * @return an empty event that carries the given control action
   */
  public static LogEventData message(Action action) {
    LogEventData message = new LogEventData();
    message.setAction(action.getWireValue());
    return message;
  }

  /**
   * @return {@code true} when the event is a control message with the given action
   */
  public static boolean is(LogEventData message, Action action) {
    return message != null && action.getWireValue().equals(message.getAction());
  }

  /**
   * @deprecated use {@link #message(Action)} instead
   */
  @Deprecated
  public static LogEventData message(String action) {
    LogEventData message = new LogEventData();
    message.setAction(action);
    return message;
  }

  /**
   * @deprecated use {@link #is(LogEventData, Action)} instead
   */
  @Deprecated
  public static boolean is(LogEventData message, String action) {
    return message != null && action.equals(message.getAction());
  }
}
