package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StorageSizeTest {
  @TempDir Path tempDir;

  @Test
  void allocatedSizeIsAtLeastApparentSizeAndUsesBlocksForMultiKilobyteFiles() throws Exception {
    Path file = tempDir.resolve("large.log");
    Files.write(file, new byte[8192]);

    long allocatedBytes = StorageSize.allocatedBytes(file);

    assertTrue(allocatedBytes >= Files.size(file));
    assertTrue(allocatedBytes >= 4096);
  }

  @Test
  void missingFileHasZeroAllocatedSize() {
    assertEquals(0, StorageSize.allocatedBytes(tempDir.resolve("missing.log")));
  }
}
