package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Verifies the reading and writing of the blocks of a file shard, see {@link FileShardBlockIo}. */
class FileShardBlockIoTest {

  @TempDir Path tempDir;

  @Test
  void compressedBlockYieldsItsLinesBack() throws IOException {
    // GIVEN: a file holding a block of two lines, one of them with multi-byte characters
    Path file = tempDir.resolve("0.log");
    int blockSize = writeBlock(file, 0, linesOf("héllo wörld", "second"));
    List<String> lines = new ArrayList<>();

    // WHEN
    boolean goesOn = FileShardBlockIo.pumpBlockLines(file, 0, blockSize, lines::add);

    // THEN: the lines come back in order and the traversal was not ended
    assertTrue(goesOn);
    assertEquals(List.of("héllo wörld", "second"), lines);
  }

  @Test
  void consumerCanStopTheTraversal() throws IOException {
    // GIVEN
    Path file = tempDir.resolve("0.log");
    int blockSize = writeBlock(file, 0, linesOf("first", "second", "third"));
    List<String> lines = new ArrayList<>();

    // WHEN: the consumer stops after the first line
    boolean goesOn =
        FileShardBlockIo.pumpBlockLines(
            file, 0, blockSize, line -> lines.add(line) && lines.size() < 1);

    // THEN
    assertFalse(goesOn);
    assertEquals(List.of("first"), lines);
  }

  @Test
  void blocksAreWrittenAndReadBackAtTheirOffsets() throws IOException {
    // GIVEN: two blocks written one after the other into one file
    Path file = tempDir.resolve("0.log");
    int firstBlockSize = writeBlock(file, 0, linesOf("first"));
    int secondBlockSize = writeBlock(file, firstBlockSize, linesOf("second"));

    // WHEN
    List<String> firstLines = pumpLines(file, 0, firstBlockSize);
    List<String> secondLines = pumpLines(file, firstBlockSize, secondBlockSize);

    // THEN: each block decompresses on its own, and the first one does not run into the second
    assertEquals(List.of("first"), firstLines);
    assertEquals(List.of("second"), secondLines);
  }

  @Test
  void largeBlockIsReadBackFromTheFileLineByLine() throws IOException {
    // GIVEN: a block which is far larger than the buffers of a decompressor
    String[] manyLines = new String[5_000];
    Arrays.setAll(manyLines, i -> "line " + i + " " + "x".repeat(60));
    Path file = tempDir.resolve("0.log");
    int blockSize = writeBlock(file, 0, linesOf(manyLines));

    // WHEN
    List<String> lines = pumpLines(file, 0, blockSize);

    // THEN: every line comes back in order
    assertEquals(List.of(manyLines), lines);
  }

  @Test
  void blockOverwritesWhatTheFileHoldsAtItsPosition() throws IOException {
    // GIVEN: a file which holds four bytes at the position of the block
    Path file = tempDir.resolve("0.log");
    try (FileChannel channel =
        FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
      FileShardBlockIo.writeBlock(channel, 0, "xxxx".getBytes(StandardCharsets.UTF_8));

      // WHEN: two bytes are written at the same position
      FileShardBlockIo.writeBlock(channel, 0, "yy".getBytes(StandardCharsets.UTF_8));
    }

    // THEN: the rest of the file is left as it is
    assertEquals("yyxx", Files.readString(file));
  }

  @Test
  void blockBeyondTheEndOfTheFileYieldsNothingWithoutAnException() throws IOException {
    // GIVEN: a block which the directory records as longer than the file
    Path file = tempDir.resolve("0.log");
    Files.write(file, new byte[] {1, 2, 3});

    // WHEN
    List<String> lines = pumpLines(file, 0, 10);

    // THEN: nothing is read and nothing is thrown
    assertEquals(List.of(), lines);
  }

  @Test
  void truncatedBlockYieldsTheLinesBeforeTheCutWithoutAnException() throws IOException {
    // GIVEN: a large block of which the end is missing, as after a crash
    String[] manyLines = new String[600];
    Arrays.setAll(manyLines, i -> "line " + i + " " + "x".repeat(60));
    byte[] completeBlock =
        FileShardBlockIo.compress(linesOf(manyLines).getBytes(StandardCharsets.UTF_8));
    byte[] truncatedBlock = Arrays.copyOf(completeBlock, completeBlock.length - 20);
    Path file = tempDir.resolve("0.log");
    Files.write(file, truncatedBlock);

    // WHEN
    List<String> lines = pumpLines(file, 0, truncatedBlock.length);

    // THEN: some lines before the cut are read and nothing is thrown
    assertFalse(lines.isEmpty());
    assertTrue(lines.size() < manyLines.length);
  }

  @Test
  void garbageBlockYieldsNothingWithoutAnException() throws IOException {
    // GIVEN
    Path file = tempDir.resolve("0.log");
    Files.write(file, new byte[] {1, 2, 3, 4, 5});

    // WHEN
    List<String> lines = pumpLines(file, 0, 5);

    // THEN
    assertEquals(List.of(), lines);
  }

  @Test
  void exceptionOfTheConsumerReachesTheCaller() throws IOException {
    // GIVEN
    Path file = tempDir.resolve("0.log");
    int blockSize = writeBlock(file, 0, linesOf("first"));

    // WHEN / THEN: a bug of the consumer is not mistaken for a damaged block
    IllegalStateException exception =
        assertThrows(
            IllegalStateException.class,
            () ->
                FileShardBlockIo.pumpBlockLines(
                    file,
                    0,
                    blockSize,
                    line -> {
                      throw new IllegalStateException("consumer failed");
                    }));
    assertEquals("consumer failed", exception.getMessage());
  }

  @Test
  void rawLinesArePumpedUntilTheConsumerStops() {
    // GIVEN
    List<String> lines = new ArrayList<>();

    // WHEN
    boolean goesOn =
        FileShardBlockIo.pumpRawLines(
            linesOf("first", "second", "third").getBytes(StandardCharsets.UTF_8),
            line -> lines.add(line) && lines.size() < 2);

    // THEN
    assertFalse(goesOn);
    assertEquals(List.of("first", "second"), lines);
  }

  /** Compresses the lines into one block, writes the block to the file and returns its size. */
  private static int writeBlock(Path file, long offset, String lines) throws IOException {
    byte[] block = FileShardBlockIo.compress(lines.getBytes(StandardCharsets.UTF_8));
    try (FileChannel channel =
        FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
      FileShardBlockIo.writeBlock(channel, offset, block);
    }
    return block.length;
  }

  private static List<String> pumpLines(Path file, long offset, int blockSize) {
    List<String> ret = new ArrayList<>();
    assertTrue(FileShardBlockIo.pumpBlockLines(file, offset, blockSize, ret::add));
    return ret;
  }

  private static String linesOf(String... lines) {
    return String.join("\n", lines) + "\n";
  }
}
