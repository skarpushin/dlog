package org.dlog.webapp;

import java.nio.file.Path;
import org.dlog.webapp.logs_persister.FileShard;

/**
 * Builds the paths of file shards the way the storage lays them out, for tests which look at the
 * files.
 */
public final class FileShardTestSupport {
  private FileShardTestSupport() {}

  /** Returns the file of the file shard under the given storage folder. */
  public static Path shardFile(Path basePath, FileShard fileShard) {
    String index =
        fileShard.getIndex() < 10
            ? "0" + fileShard.getIndex()
            : Integer.toString(fileShard.getIndex());
    return basePath
        .resolve(fileShard.getDate().toString())
        .resolve(index.substring(0, 2))
        .resolve(index + ".log");
  }
}
