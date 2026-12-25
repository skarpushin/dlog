package org.dlog.webapp.logs_persister;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.stream.Stream;
import liquibase.change.CheckSum;
import liquibase.change.custom.CustomChangeChecksum;
import liquibase.change.custom.CustomTaskChange;
import liquibase.database.Database;
import liquibase.exception.CustomChangeException;
import liquibase.exception.SetupException;
import liquibase.exception.ValidationErrors;
import liquibase.resource.ResourceAccessor;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Deletes legacy flat-layout log files while leaving sharded subdirectories untouched.
 *
 * <p>The changeset {@code 007-add-bucket} names the class by its fully qualified name, so the class
 * stays in this package.
 */
public class DeleteFlatLayoutLogFilesChange implements CustomTaskChange, CustomChangeChecksum {
  private static final Logger log = LogManager.getLogger(DeleteFlatLayoutLogFilesChange.class);

  private String basePath;

  public void setBasePath(String basePath) {
    this.basePath = basePath;
  }

  @Override
  public void execute(Database database) throws CustomChangeException {
    if (basePath == null || basePath.isBlank() || basePath.contains("${")) {
      log.warn(
          "Skipping legacy log cleanup because the configured log-data path is blank or unresolved");
      return;
    }

    Path directory;
    try {
      directory = Path.of(basePath);
    } catch (InvalidPathException e) {
      log.warn(
          "Skipping legacy log cleanup because the configured path is invalid: {}", basePath, e);
      return;
    }

    try {
      if (!Files.isDirectory(directory)) {
        log.warn(
            "Skipping legacy log cleanup because the log-data directory does not exist: {}",
            directory);
        return;
      }

      try (Stream<Path> paths = Files.list(directory)) {
        paths.filter(Files::isRegularFile).forEach(this::deleteFileSafely);
      }
    } catch (IOException | SecurityException e) {
      log.warn("Failed to list legacy log files in {}", directory, e);
    }
  }

  private void deleteFileSafely(Path path) {
    try {
      Files.delete(path);
    } catch (IOException | SecurityException e) {
      log.warn("Failed to delete legacy log file {}; cleanup will retry later", path, e);
    }
  }

  @Override
  public CheckSum generateChecksum() {
    return CheckSum.compute("DeleteFlatLayoutLogFilesChange:v1");
  }

  @Override
  public String getConfirmationMessage() {
    return "Deleted legacy flat-layout log files";
  }

  @Override
  public void setUp() throws SetupException {}

  @Override
  public void setFileOpener(ResourceAccessor resourceAccessor) {}

  @Override
  public ValidationErrors validate(Database database) {
    return new ValidationErrors();
  }
}
