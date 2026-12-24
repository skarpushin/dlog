package org.dlog.webapp.utils;

import java.util.List;

/**
 * Represents the user-selectable display preferences of the traces index page, namely how many rows
 * to display at once and how many newest matching spans the "Log contains" search may scan.
 *
 * <p>Both preferences are passed from the browser in cookies ({@link #PAGE_SIZE_COOKIE_NAME},
 * {@link #SCAN_LIMIT_COOKIE_NAME}) and are set by the selectors in the top menu row. A cookie value
 * is never trusted: missing, blank and unparsable values resolve to the default, numbers outside
 * the supported range are clamped into it.
 */
public final class IndexPreferences {

  public static final String PAGE_SIZE_COOKIE_NAME = "page-size";
  public static final String SCAN_LIMIT_COOKIE_NAME = "scan-limit";

  /** Holds the options offered by the menu row selector; the default is part of the list. */
  public static final List<Integer> PAGE_SIZE_OPTIONS = List.of(40, 50, 100, 150, 200, 500, 1000);

  /**
   * Holds the options offered by the menu row selector for the log-contents scan window; the
   * default is part of the list.
   */
  public static final List<Integer> SCAN_LIMIT_OPTIONS =
      List.of(500, 1000, 2000, 5000, 10000, 20000);

  public static final int DEFAULT_PAGE_SIZE = 40;
  public static final int DEFAULT_SCAN_LIMIT = 1000;

  /** Holds the largest offered page size; anything bigger is clamped back. */
  public static final int MAX_PAGE_SIZE = 1000;

  /**
   * Holds the hard upper bound for the log-contents scan window; the scan reads and parses trace
   * log files, so its cost grows linearly with the window.
   */
  public static final int MAX_SCAN_LIMIT = 20000;

  private static final int MIN_VALUE = 1;

  private IndexPreferences() {}

  /** Resolves the {@code page-size} cookie into a valid page size. */
  public static int resolvePageSize(String cookieValue) {
    return resolve(cookieValue, DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE);
  }

  /** Resolves the {@code scan-limit} cookie into a valid log-contents scan window. */
  public static int resolveScanLimit(String cookieValue) {
    return resolve(cookieValue, DEFAULT_SCAN_LIMIT, MAX_SCAN_LIMIT);
  }

  private static int resolve(String cookieValue, int defaultValue, int maxValue) {
    if (cookieValue == null || cookieValue.isBlank()) {
      return defaultValue;
    }
    try {
      return Math.max(MIN_VALUE, Math.min(maxValue, Integer.parseInt(cookieValue.trim())));
    } catch (NumberFormatException e) {
      return defaultValue;
    }
  }
}
