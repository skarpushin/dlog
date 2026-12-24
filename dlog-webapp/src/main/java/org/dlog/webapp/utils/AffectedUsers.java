package org.dlog.webapp.utils;

import java.util.Set;
import java.util.stream.Collectors;

/** Formats the users affected by an exception the way the exceptions page lists them. */
public final class AffectedUsers {
  /** Holds how many affected users the page lists for one exception. */
  private static final int MAX_LISTED = 10;

  private static final String SEPARATOR = ", ";
  private static final String MORE = ", ...";

  private AffectedUsers() {}

  /**
   * Lists the given users in alphabetical order, at most ten of them, followed by {@code ", ..."}
   * when the set holds more.
   *
   * @param users affected users; {@code null} yields an empty string
   */
  public static String format(Set<String> users) {
    if (users == null) {
      return "";
    }
    String listed =
        users.stream().sorted().limit(MAX_LISTED).collect(Collectors.joining(SEPARATOR));
    return users.size() > MAX_LISTED ? listed + MORE : listed;
  }
}
