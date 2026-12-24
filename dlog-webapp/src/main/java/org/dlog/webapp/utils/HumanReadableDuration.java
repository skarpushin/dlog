package org.dlog.webapp.utils;

/**
 * Renders a duration in a compact human-readable form with the two most significant units, e.g. "3
 * d 4 h", "5 min 30 s" or "42 s"; anything below a second renders as "&lt;1 s".
 */
public final class HumanReadableDuration {

  private static final long SECOND = 1000;
  private static final long MINUTE = 60 * SECOND;
  private static final long HOUR = 60 * MINUTE;
  private static final long DAY = 24 * HOUR;

  private HumanReadableDuration() {}

  public static String format(long durationMillis) {
    long v = Math.abs(durationMillis);
    if (v < SECOND) {
      return "<1 s";
    }
    if (v < MINUTE) {
      return v / SECOND + " s";
    }
    if (v < HOUR) {
      return twoUnits(v / MINUTE, "min", (v % MINUTE) / SECOND, "s");
    }
    if (v < DAY) {
      return twoUnits(v / HOUR, "h", (v % HOUR) / MINUTE, "min");
    }
    return twoUnits(v / DAY, "d", (v % DAY) / HOUR, "h");
  }

  /** Renders the larger unit first and the smaller one only when it is non-zero. */
  private static String twoUnits(long large, String largeUnit, long small, String smallUnit) {
    if (small == 0) {
      return large + " " + largeUnit;
    }
    return large + " " + largeUnit + " " + small + " " + smallUnit;
  }
}
