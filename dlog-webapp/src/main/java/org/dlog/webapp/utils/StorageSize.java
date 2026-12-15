package org.dlog.webapp.utils;

import java.nio.file.Files;
import java.nio.file.Path;

public final class StorageSize {
  private static final long BYTES_PER_BLOCK = 512;

  private StorageSize() {}

  /**
   * Returns allocated bytes for a file where the filesystem exposes them, falling back to apparent
   * size on unsupported filesystems. Returns zero if neither measurement is available.
   */
  public static long allocatedBytes(Path file) {
    try {
      Object blocks = Files.getAttribute(file, "unix:blocks");
      if (blocks instanceof Number number) {
        return number.longValue() * BYTES_PER_BLOCK;
      }
    } catch (Exception ignored) {
      // Fall back to the portable apparent-size API.
    }

    try {
      return Files.size(file);
    } catch (Exception ignored) {
      return 0;
    }
  }
}
