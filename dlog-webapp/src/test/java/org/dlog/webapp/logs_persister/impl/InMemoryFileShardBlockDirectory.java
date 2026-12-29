package org.dlog.webapp.logs_persister.impl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.dlog.webapp.db.rows.FileShardBlockRow;
import org.dlog.webapp.logs_persister.FileShard;
import org.dlog.webapp.logs_persister.FileShardBlockDirectory;

/** Keeps the block directory in memory, for tests of the storage which have no database. */
final class InMemoryFileShardBlockDirectory implements FileShardBlockDirectory {
  private static final Comparator<FileShardBlockRow> BY_FILE_SHARD_AND_OFFSET =
      Comparator.comparing(FileShardBlockRow::getFileShardDate)
          .thenComparingInt(FileShardBlockRow::getFileShardIndex)
          .thenComparingLong(FileShardBlockRow::getBlockOffset);

  private final List<FileShardBlockRow> rows = new CopyOnWriteArrayList<>();

  @Override
  public void addBlock(
      FileShard fileShard, long blockOffset, int compressedSize, Collection<String> traceIds) {
    for (String traceId : traceIds) {
      FileShardBlockRow row = new FileShardBlockRow();
      row.setId((long) rows.size() + 1);
      row.setFileShardDate(fileShard.getDate());
      row.setFileShardIndex(fileShard.getIndex());
      row.setBlockOffset(blockOffset);
      row.setCompressedSize(compressedSize);
      row.setTraceId(traceId);
      rows.add(row);
    }
  }

  @Override
  public List<FileShardBlockRow> findBlocks(FileShard fileShard) {
    List<FileShardBlockRow> ret = new ArrayList<>();
    for (FileShardBlockRow row : rows) {
      boolean inFileShard =
          fileShard.getDate().equals(row.getFileShardDate())
              && fileShard.getIndex() == row.getFileShardIndex();
      boolean recordedAlready =
          ret.stream().anyMatch(block -> block.getBlockOffset() == row.getBlockOffset());
      if (inFileShard && !recordedAlready) {
        FileShardBlockRow block = new FileShardBlockRow();
        block.setFileShardDate(row.getFileShardDate());
        block.setFileShardIndex(row.getFileShardIndex());
        block.setBlockOffset(row.getBlockOffset());
        block.setCompressedSize(row.getCompressedSize());
        ret.add(block);
      }
    }
    return ret;
  }

  @Override
  public List<FileShardBlockRow> findBlocksOfTraces(Collection<String> traceIds) {
    if (traceIds.isEmpty()) {
      return List.of();
    }
    return rows.stream()
        .filter(row -> traceIds.contains(row.getTraceId()))
        .sorted(BY_FILE_SHARD_AND_OFFSET)
        .toList();
  }

  /** Returns every recorded row, one per trace and block. */
  List<FileShardBlockRow> rows() {
    return List.copyOf(rows);
  }
}
