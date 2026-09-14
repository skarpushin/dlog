package org.dlog.shared.netty;

public class ExceptionUtils {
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
