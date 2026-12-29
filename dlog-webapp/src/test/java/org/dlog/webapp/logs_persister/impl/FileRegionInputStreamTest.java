package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Verifies {@link FileRegionInputStream}, which reads one region of a file. */
class FileRegionInputStreamTest {

  @TempDir Path tempDir;

  @Test
  void readsOnlyTheBytesOfTheRegion() throws IOException {
    // GIVEN: a file of ten bytes and the region of the four bytes in its middle
    Path file = Files.write(tempDir.resolve("data"), new byte[] {0, 1, 2, 3, 4, 5, 6, 7, 8, 9});
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
      FileRegionInputStream region = new FileRegionInputStream(channel, 3, 4);

      // WHEN
      byte[] readBytes = readAll(region);

      // THEN: the region yields exactly its bytes, and its reader learns that it is at its end
      assertArrayEquals(new byte[] {3, 4, 5, 6}, readBytes);
      assertEquals(0, region.available());
      assertEquals(-1, region.read(new byte[1], 0, 1));
    }
  }

  @Test
  void readsTheBytesOneByOne() throws IOException {
    // GIVEN: a region of three bytes at the start of a file
    Path file = Files.write(tempDir.resolve("data"), new byte[] {10, 20, 30, 40});
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
      FileRegionInputStream region = new FileRegionInputStream(channel, 0, 3);

      // WHEN
      int first = region.read();
      int second = region.read();
      int third = region.read();

      // THEN
      assertEquals(10, first);
      assertEquals(20, second);
      assertEquals(30, third);
      assertEquals(0, region.available());
      assertEquals(-1, region.read());
    }
  }

  @Test
  void tellsWhetherItHasBytesLeft() throws IOException {
    // GIVEN: a region of two bytes
    Path file = Files.write(tempDir.resolve("data"), new byte[] {1, 2, 3});
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
      FileRegionInputStream region = new FileRegionInputStream(channel, 1, 2);

      // WHEN / THEN
      assertEquals(1, region.available());
      region.read();
      assertEquals(1, region.available());
      region.read();
      assertEquals(0, region.available());
    }
  }

  @Test
  void regionEndsWhereTheFileEnds() throws IOException {
    // GIVEN: a region which is recorded as longer than the file
    Path file = Files.write(tempDir.resolve("data"), new byte[] {1, 2, 3});
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
      FileRegionInputStream region = new FileRegionInputStream(channel, 1, 10);

      // WHEN
      byte[] readBytes = readAll(region);

      // THEN: the bytes which exist are read, and the region ends without an exception
      assertArrayEquals(new byte[] {2, 3}, readBytes);
    }
  }

  @Test
  void regionOfNoBytesEndsAtOnce() throws IOException {
    // GIVEN: an empty region
    Path file = Files.write(tempDir.resolve("data"), new byte[] {1, 2, 3});
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
      FileRegionInputStream region = new FileRegionInputStream(channel, 0, 0);

      // WHEN / THEN
      assertEquals(-1, region.read());
      assertEquals(0, region.available());
    }
  }

  @Test
  void doesNotMoveThePositionOfTheChannel() throws IOException {
    // GIVEN: a channel which reads from the start of the file
    Path file = Files.write(tempDir.resolve("data"), new byte[] {1, 2, 3, 4});
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
      FileRegionInputStream region = new FileRegionInputStream(channel, 2, 2);

      // WHEN: the region is read through, then the channel itself
      readAll(region);
      ByteBuffer buffer = ByteBuffer.allocate(4);
      channel.read(buffer);

      // THEN: the channel still reads from where it was
      assertArrayEquals(new byte[] {1, 2, 3, 4}, buffer.array());
    }
  }

  @Test
  void rejectsANegativeOffsetOrLength() throws IOException {
    // GIVEN
    Path file = Files.write(tempDir.resolve("data"), new byte[] {1});
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
      // WHEN / THEN
      assertThrows(IllegalArgumentException.class, () -> new FileRegionInputStream(channel, -1, 1));
      assertThrows(IllegalArgumentException.class, () -> new FileRegionInputStream(channel, 0, -1));
    }
  }

  private static byte[] readAll(FileRegionInputStream region) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[3];
    int readBytes;
    while ((readBytes = region.read(buffer, 0, buffer.length)) != -1) {
      out.write(buffer, 0, readBytes);
    }
    return out.toByteArray();
  }
}
