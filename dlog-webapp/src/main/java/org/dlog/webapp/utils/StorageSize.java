package org.dlog.webapp.utils;

import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Measures the size of stored files. The size is the apparent file size: the JDK offers no way to
 * read the blocks a filesystem allocates around a file, so a small file is counted with its own
 * bytes only.
 */
public final class StorageSize {
  private static final Logger log = LoggerFactory.getLogger(StorageSize.class);

  private StorageSize() {}

  /**
   * Returns the size of the file in bytes. A file whose size cannot be read counts as zero: the
   * clean-up task deletes stored files concurrently with the measurements, and a size which cannot
   * be read must neither fail the deletion of the file nor the measurement of the whole directory.
   *
   * @param file the file to measure; it may not exist any more
   * @return size of the file in bytes, zero when it cannot be read
   */
  public static long sizeBytes(Path file) {
    try {
      return Files.size(file);
    } catch (Exception e) {
      log.debug("Size of {} counts as zero", file, e);
      return 0;
    }
  }
}
