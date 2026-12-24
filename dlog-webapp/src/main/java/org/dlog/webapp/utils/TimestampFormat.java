package org.dlog.webapp.utils;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Formats epoch milliseconds as the date-time shown on the DLog pages, {@code yyyy-MM-dd
 * HH:mm:ss.SSS} in the timezone of the user. The templates call it instead of formatting timestamps
 * themselves.
 */
public final class TimestampFormat {
  private static final DateTimeFormatter DATE_TIME_WITH_SECONDS =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

  private TimestampFormat() {}

  /**
   * @param timestampMillis epoch millis of the moment to format
   * @param zone timezone the moment is rendered in
   * @return the moment formatted as {@code yyyy-MM-dd HH:mm:ss.SSS} in {@code zone}
   */
  public static String format(long timestampMillis, ZoneId zone) {
    return DATE_TIME_WITH_SECONDS.format(
        Instant.ofEpochMilli(timestampMillis).atZone(zone).toLocalDateTime());
  }
}
