package org.dlog.webapp.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import liquibase.change.CheckSum;
import org.dlog.webapp.logs_persister.DeleteFlatLayoutLogFilesChange;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DeleteFlatLayoutLogFilesChangeTest {

  @TempDir Path tempDir;

  @Test
  void deletesOnlyRegularFilesDirectlyUnderBasePath() throws Exception {
    Path shardedFile = tempDir.resolve("2026-01-02").resolve("ab").resolve("trace");
    Files.createDirectories(shardedFile.getParent());
    Files.writeString(tempDir.resolve("old-trace"), "legacy");
    Files.writeString(shardedFile, "sharded");

    changeFor(tempDir).execute(null);

    assertFalse(Files.exists(tempDir.resolve("old-trace")));
    assertTrue(Files.exists(shardedFile));
    assertTrue(Files.isDirectory(shardedFile.getParent()));
  }

  @Test
  void unresolvedAndMissingPathsAreNoOps() throws Exception {
    Files.writeString(tempDir.resolve("old-trace"), "legacy");

    changeFor(Path.of("${logdataBasePath}")).execute(null);
    changeFor(tempDir.resolve("missing")).execute(null);
    changeFor(Path.of(" ")).execute(null);

    assertTrue(Files.exists(tempDir.resolve("old-trace")));
  }

  @Test
  void checksumDoesNotDependOnConfiguredPath() {
    CheckSum first = changeFor(tempDir).generateChecksum();
    CheckSum second = changeFor(tempDir.resolve("another-path")).generateChecksum();

    assertEquals(first, second);
  }

  private static DeleteFlatLayoutLogFilesChange changeFor(Path path) {
    DeleteFlatLayoutLogFilesChange ret = new DeleteFlatLayoutLogFilesChange();
    ret.setBasePath(path.toString());
    return ret;
  }
}
