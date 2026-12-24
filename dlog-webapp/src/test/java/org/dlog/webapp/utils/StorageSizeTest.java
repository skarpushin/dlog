package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StorageSizeTest {
  @TempDir Path tempDir;

  @Test
  void reportsTheFileSize() throws Exception {
    Path file = tempDir.resolve("sized.log");
    Files.write(file, new byte[8192]);

    assertEquals(Files.size(file), StorageSize.sizeBytes(file));
  }

  @Test
  void missingFileHasZeroSize() {
    assertEquals(0, StorageSize.sizeBytes(tempDir.resolve("missing.log")));
  }

  @Test
  void fileWhoseSizeCannotBeReadHasZeroSize() {
    // A name longer than the file system accepts makes the JDK fail with an IOException which is
    // not the "no such file" one
    Path tooLongName = tempDir.resolve("x".repeat(300));

    assertThrows(IOException.class, () -> Files.size(tooLongName));
    assertEquals(0, StorageSize.sizeBytes(tooLongName));
  }
}
