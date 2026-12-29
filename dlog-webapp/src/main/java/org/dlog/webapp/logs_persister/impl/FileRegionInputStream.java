package org.dlog.webapp.logs_persister.impl;

import com.google.common.base.Preconditions;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/**
 * Reads one region of a file, from its offset up to its end, as a stream. The region is read from
 * the file only as far as the reader asks for, so that a block of a file shard can be decompressed
 * while it is read instead of being loaded into memory first. The stream leaves the file channel to
 * its owner: closing the stream does not close the channel.
 */
final class FileRegionInputStream extends InputStream {
  private final FileChannel channel;
  private long position;
  private long remainingBytes;

  FileRegionInputStream(FileChannel channel, long offset, long length) {
    Preconditions.checkNotNull(channel, "channel must not be null");
    Preconditions.checkArgument(offset >= 0, "offset must be >= 0: " + offset);
    Preconditions.checkArgument(length >= 0, "length must be >= 0: " + length);
    this.channel = channel;
    this.position = offset;
    this.remainingBytes = length;
  }

  @Override
  public int read() throws IOException {
    byte[] singleByte = new byte[1];
    int readBytes = read(singleByte, 0, 1);
    return readBytes == -1 ? -1 : singleByte[0] & 0xff;
  }

  @Override
  public int read(byte[] buffer, int offset, int length) throws IOException {
    if (remainingBytes == 0) {
      return -1;
    }
    int readBytes =
        channel.read(
            ByteBuffer.wrap(buffer, offset, (int) Math.min(length, remainingBytes)), position);
    if (readBytes == -1) {
      // The file ends before the region does
      remainingBytes = 0;
      return -1;
    }
    position += readBytes;
    remainingBytes -= readBytes;
    return readBytes;
  }

  /**
   * Tells whether the region has bytes left, which decides for a gzip reader whether a member
   * follows.
   */
  @Override
  public int available() {
    return remainingBytes == 0 ? 0 : 1;
  }
}
