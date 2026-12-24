package org.dlog.shared.netty;

/** Joins the messages of an exception and of every exception below it into one line. */
public final class ExceptionUtils {
  private ExceptionUtils() {}

  /**
   * @param t the exception; {@code null} yields an empty string
   * @return the class name and message of each exception of the chain, from {@code t} down to its
   *     root cause, joined by {@code " -> "}
   */
  public static String getAllMessagesRaw(Throwable t) {
    if (t == null) {
      return "";
    }

    StringBuilder ret = new StringBuilder();

    Throwable cur = t;
    while (cur != null) {
      if (cur == cur.getCause()) {
        break;
      }

      if (ret.length() > 0) {
        ret.append(" -> ");
      }

      ret.append(cur.getClass().getSimpleName());
      ret.append(" (");
      ret.append(cur.getLocalizedMessage());
      ret.append(")");
      cur = cur.getCause();
    }

    return ret.toString();
  }
}
