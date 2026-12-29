package org.dlog.webapp.logs_persister.impl;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads and writes the blocks of a file shard. A block is one gzip member which holds the stored
 * lines of a short period, see {@link org.dlog.webapp.logs_persister.LogLinesIoService}.
 */
final class FileShardBlockIo {
  private static final Logger log = LoggerFactory.getLogger(FileShardBlockIo.class);

  private FileShardBlockIo() {}

  /**
   * Compresses the lines of one block into one gzip member.
   *
   * @param rawBlock the stored lines of the block, each terminated with a line feed
   * @return the compressed block
   */
  static byte[] compress(byte[] rawBlock) {
    ByteArrayOutputStream out = new ByteArrayOutputStream(estimatedCompressedSize(rawBlock.length));
    try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
      gzip.write(rawBlock);
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to compress a block of log lines", e);
    }
    return out.toByteArray();
  }

  private static int estimatedCompressedSize(int rawSize) {
    return Math.min(rawSize, 64 * 1024);
  }

  /**
   * Writes the block to the file at the given position, overwriting whatever the file holds there.
   *
   * @throws IOException when the block cannot be written
   */
  static void writeBlock(FileChannel channel, long position, byte[] block) throws IOException {
    ByteBuffer buffer = ByteBuffer.wrap(block);
    long writtenBytes = 0;
    while (buffer.hasRemaining()) {
      writtenBytes += channel.write(buffer, position + writtenBytes);
    }
  }

  /**
   * Decompresses the block which lies in the file at the given offset and offers its lines to the
   * consumer one by one until the consumer stops the traversal or the block ends. The block is read
   * from the file while it is decompressed, so only the lines of the moment are held in memory. A
   * block which cannot be read and decompressed up to its end yields the lines before that point
   * and ends the traversal without an exception.
   *
   * @param compressedSize the size of the block in the file, in bytes
   * @return {@code false} when the consumer ended the traversal
   */
  static boolean pumpBlockLines(
      Path file, long offset, int compressedSize, Function<String, Boolean> lineConsumer) {
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ);
        GZIPInputStream block =
            new GZIPInputStream(new FileRegionInputStream(channel, offset, compressedSize))) {
      return pumpLines(new InputStreamReader(block, StandardCharsets.UTF_8), lineConsumer);
    } catch (IOException e) {
      log.debug(
          "Block at offset {} of file {} cannot be decompressed up to its end", offset, file, e);
      return true;
    }
  }

  /**
   * Offers the uncompressed lines to the consumer one by one until the consumer stops the traversal
   * or the lines end.
   *
   * @return {@code false} when the consumer ended the traversal
   */
  static boolean pumpRawLines(byte[] rawLines, Function<String, Boolean> lineConsumer) {
    try (Reader reader =
        new InputStreamReader(new ByteArrayInputStream(rawLines), StandardCharsets.UTF_8)) {
      return pumpLines(reader, lineConsumer);
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to read the pending block of log lines", e);
    }
  }

  private static boolean pumpLines(Reader reader, Function<String, Boolean> lineConsumer)
      throws IOException {
    BufferedReader bufferedReader = new BufferedReader(reader);
    String line;
    while ((line = bufferedReader.readLine()) != null) {
      if (!lineConsumer.apply(line)) {
        return false;
      }
    }
    return true;
  }
}
