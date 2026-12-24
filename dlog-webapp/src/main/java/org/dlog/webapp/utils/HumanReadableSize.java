package org.dlog.webapp.utils;

public final class HumanReadableSize {

  public static final int KB_FACTOR = 1024;
  public static final int MB_FACTOR = KB_FACTOR * 1024;
  public static final int GB_FACTOR = MB_FACTOR * 1024;

  /** Unit a human-readable size is expressed in. */
  public enum Unit {
    KB(KB_FACTOR),
    MB(MB_FACTOR),
    GB(GB_FACTOR);

    private final int bytesPerUnit;

    Unit(int bytesPerUnit) {
      this.bytesPerUnit = bytesPerUnit;
    }

    /**
     * @return the unit written that way in a human-readable size, or {@code null} when there is
     *     none
     */
    public static Unit fromName(String name) {
      for (Unit unit : values()) {
        if (unit.name().equals(name)) {
          return unit;
        }
      }
      return null;
    }
  }

  private HumanReadableSize() {}

  /**
   * @return the byte count; a value without a unit is a plain number of bytes
   */
  public static long humanReadableSizeToByteCount(String humanReadableSize) {
    String[] parts = humanReadableSize.split(" ");
    if (parts.length == 1) {
      return Long.parseLong(parts[0]);
    }

    Unit unit = Unit.fromName(parts[1]);
    if (unit == null) {
      throw new IllegalArgumentException(
          "Format unsupported: '" + humanReadableSize + "'. Example: '1 GB'");
    }
    return unit.bytesPerUnit * Long.parseLong(parts[0]);
  }
}
