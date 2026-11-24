package org.dlog.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReferenceFileReaderTest {

  @TempDir Path tempDir;

  @Test
  void readsHeaderTracesAndSummaryOfCompleteFile() throws IOException {
    Path file = tempDir.resolve("reference.jsonl");
    try (ReferenceFileWriter writer = new ReferenceFileWriter(file.toString())) {
      ReferenceRunHeader header = new ReferenceRunHeader();
      header.setRunId("abc12345");
      header.setSeed(42);
      writer.writeRunHeader(header);
      writer.writeTrace(new TraceReference("t1", 3, 5, 100, "aa"));
      writer.writeTrace(new TraceReference("t2", 4, 6, 200, "bb"));
      ReferenceRunSummary summary = new ReferenceRunSummary();
      summary.setRunId("abc12345");
      summary.setTracesCompleted(2);
      writer.writeSummary(summary);
    }

    ReferenceFileReader reader = ReferenceFileReader.read(file.toString());
    assertEquals(2, reader.getTraces().size());
    assertEquals("t1", reader.getTraces().get(0).getTraceId());
    assertEquals(100L, reader.getTraces().get(0).getTotalMessagesLength());
    assertEquals("bb", reader.getTraces().get(1).getMessagesHash());
    assertEquals("abc12345", reader.getHeader().getRunId());
    assertEquals(2L, reader.getSummary().getTracesCompleted());
    assertEquals(0, reader.getMalformedLines());
  }

  @Test
  void toleratesTruncatedFileWithoutSummary() throws IOException {
    // what an interrupted run leaves behind
    Path file = tempDir.resolve("reference.jsonl");
    try (ReferenceFileWriter writer = new ReferenceFileWriter(file.toString())) {
      ReferenceRunHeader header = new ReferenceRunHeader();
      header.setRunId("abc12345");
      writer.writeRunHeader(header);
      writer.writeTrace(new TraceReference("t1", 1, 1, 2, "aa"));
    }

    ReferenceFileReader reader = ReferenceFileReader.read(file.toString());
    assertEquals(1, reader.getTraces().size());
    assertEquals("abc12345", reader.getHeader().getRunId());
    assertNull(reader.getSummary());
    assertEquals(0, reader.getMalformedLines());
  }

  @Test
  void toleratesFileWithoutHeader() throws IOException {
    Path file = tempDir.resolve("reference.jsonl");
    Gson gson = new Gson();
    Files.write(
        file,
        List.of(gson.toJson(new TraceReference("t1", 1, 1, 2, "aa"))),
        StandardCharsets.UTF_8);

    ReferenceFileReader reader = ReferenceFileReader.read(file.toString());
    assertNull(reader.getHeader());
    assertNull(reader.getSummary());
    assertEquals(1, reader.getTraces().size());
    assertEquals(0, reader.getMalformedLines());
  }

  @Test
  void skipsBlankAndMalformedLinesButCountsThem() throws IOException {
    Path file = tempDir.resolve("reference.jsonl");
    List<String> lines =
        List.of(
            "",
            "   ",
            "not json at all",
            "{\"no-record-type\":true}",
            "{\"recordType\":\"trace\",\"traceId\":\"\"}",
            "{\"recordType\":\"trace\",\"traceId\":\"t1\",\"eventCount\":2,\"lineCount\":2,"
                + "\"totalMessagesLength\":4,\"messagesHash\":\"aa\"}");
    Files.write(file, lines, StandardCharsets.UTF_8);

    ReferenceFileReader reader = ReferenceFileReader.read(file.toString());
    assertEquals(1, reader.getTraces().size());
    assertEquals("t1", reader.getTraces().get(0).getTraceId());
    assertEquals(2L, reader.getTraces().get(0).getEventCount());
    assertNull(reader.getHeader());
    assertNull(reader.getSummary());
    // garbage line + object without recordType + trace without traceId
    assertEquals(3, reader.getMalformedLines());
  }

  @Test
  void lastRecordWinsForHeaderAndSummary() throws IOException {
    // a file that contains more than one run (appended second run) is not expected, but reading
    // must not crash: the most recent header/summary simply wins
    Path file = tempDir.resolve("reference.jsonl");
    try (ReferenceFileWriter writer = new ReferenceFileWriter(file.toString())) {
      ReferenceRunHeader first = new ReferenceRunHeader();
      first.setRunId("first");
      writer.writeRunHeader(first);
      ReferenceRunHeader second = new ReferenceRunHeader();
      second.setRunId("second");
      writer.writeRunHeader(second);
    }

    ReferenceFileReader reader = ReferenceFileReader.read(file.toString());
    assertEquals("second", reader.getHeader().getRunId());
    assertEquals(0, reader.getTraces().size());
  }
}
