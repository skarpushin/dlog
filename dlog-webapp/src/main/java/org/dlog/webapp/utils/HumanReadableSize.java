package org.dlog.webapp.utils;

public final class HumanReadableSize {

  public static final int KB_FACTOR = 1024;
  public static final int MB_FACTOR = KB_FACTOR * 1024;
  public static final int GB_FACTOR = MB_FACTOR * 1024;

  private HumanReadableSize() {}

  public static long humanReadableSizeToByteCount(String humanReadableSize) {
    String[] parts = humanReadableSize.split(" ");
    if (parts.length == 1) {
      return Long.parseLong(parts[0]);
    }

    switch (parts[1]) {
      case "KB":
        return KB_FACTOR * Long.parseLong(parts[0]);
      case "MB":
        return MB_FACTOR * Long.parseLong(parts[0]);
      case "GB":
        return GB_FACTOR * Long.parseLong(parts[0]);
      default:
        throw new IllegalArgumentException(
            "Format unsupported: '" + humanReadableSize + "'. Example: '1 GB'");
    }
  }
}
