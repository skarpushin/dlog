package org.dlog.webapp.logs_persister.impl;

import com.google.common.base.Preconditions;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.dlog.webapp.db.dao.FileShardBlockRowDao;
import org.dlog.webapp.db.dao.FileShardBlockRowService;
import org.dlog.webapp.db.rows.FileShardBlockRow;
import org.dlog.webapp.logs_persister.FileShard;
import org.dlog.webapp.logs_persister.FileShardBlockDirectory;

/** Keeps the block directory in the {@code file_shard_blocks} table. */
public class FileShardBlockDirectoryImpl implements FileShardBlockDirectory {
  private final FileShardBlockRowService fileShardBlockRowService;
  private final FileShardBlockRowDao fileShardBlockRowDao;

  public FileShardBlockDirectoryImpl(
      FileShardBlockRowService fileShardBlockRowService,
      FileShardBlockRowDao fileShardBlockRowDao) {
    Preconditions.checkNotNull(
        fileShardBlockRowService, "fileShardBlockRowService must not be null");
    Preconditions.checkNotNull(fileShardBlockRowDao, "fileShardBlockRowDao must not be null");
    this.fileShardBlockRowService = fileShardBlockRowService;
    this.fileShardBlockRowDao = fileShardBlockRowDao;
  }

  @Override
  public void addBlock(
      FileShard fileShard, long blockOffset, int compressedSize, Collection<String> traceIds) {
    Preconditions.checkNotNull(fileShard, "fileShard must not be null");
    Preconditions.checkNotNull(traceIds, "traceIds must not be null");
    List<FileShardBlockRow> rows = new ArrayList<>(traceIds.size());
    for (String traceId : traceIds) {
      FileShardBlockRow row = new FileShardBlockRow();
      row.setFileShardDate(fileShard.getDate());
      row.setFileShardIndex(fileShard.getIndex());
      row.setBlockOffset(blockOffset);
      row.setCompressedSize(compressedSize);
      row.setTraceId(traceId);
      rows.add(row);
    }
    fileShardBlockRowDao.insertBlocks(rows);
  }

  @Override
  public List<FileShardBlockRow> findBlocks(FileShard fileShard) {
    Preconditions.checkNotNull(fileShard, "fileShard must not be null");
    return fileShardBlockRowService.findBlocksOfFileShard(
        fileShard.getDate(), fileShard.getIndex());
  }

  @Override
  public List<FileShardBlockRow> findBlocksOfTraces(Collection<String> traceIds) {
    Preconditions.checkNotNull(traceIds, "traceIds must not be null");
    if (traceIds.isEmpty()) {
      return List.of();
    }
    return fileShardBlockRowService.findBlocksOfTraces(traceIds);
  }
}
