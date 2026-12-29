package org.dlog.webapp.db.rows;

import java.time.LocalDate;
import org.summerb.easycrud.row.HasAutoincrementId;

/**
 * Represents one block of a file shard in the directory of the shard, for one trace which has lines
 * in the block: the table holds one row per trace and block. A block is one gzip member of the
 * shard file which holds the lines written during a short period, see {@link
 * org.dlog.webapp.logs_persister.LogLinesIoService}.
 */
public class FileShardBlockRow implements HasAutoincrementId {
  private Long id;

  /** Holds the UTC date of the directory which contains the shard file. */
  private LocalDate fileShardDate;

  /** Holds the index of the shard file inside its date directory. */
  private int fileShardIndex;

  /** Holds the offset of the block in the shard file, in bytes. */
  private long blockOffset;

  /** Holds the size of the block in the shard file, in bytes, which is its compressed size. */
  private int compressedSize;

  /** Holds the id of the trace which has lines in the block. */
  private String traceId;

  @Override
  public Long getId() {
    return id;
  }

  @Override
  public void setId(Long id) {
    this.id = id;
  }

  public LocalDate getFileShardDate() {
    return fileShardDate;
  }

  public void setFileShardDate(LocalDate fileShardDate) {
    this.fileShardDate = fileShardDate;
  }

  public int getFileShardIndex() {
    return fileShardIndex;
  }

  public void setFileShardIndex(int fileShardIndex) {
    this.fileShardIndex = fileShardIndex;
  }

  public long getBlockOffset() {
    return blockOffset;
  }

  public void setBlockOffset(long blockOffset) {
    this.blockOffset = blockOffset;
  }

  public int getCompressedSize() {
    return compressedSize;
  }

  public void setCompressedSize(int compressedSize) {
    this.compressedSize = compressedSize;
  }

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }
}
