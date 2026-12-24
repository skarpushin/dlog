package org.dlog.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReferenceFileWriterTest {

  @TempDir Path tempDir;

  @Test
  void writesHeaderTracesAndSummaryAsJsonl() throws IOException {
    Path file = tempDir.resolve("reference.jsonl");
    try (ReferenceFileWriter writer = new ReferenceFileWriter(file.toString())) {
      ReferenceRunHeaderDto header = new ReferenceRunHeaderDto();
      header.setRunId("abc12345");
      header.setSeed(42);
      header.setPort(4223);
      writer.writeRunHeader(header);

      writer.writeTrace(
          new TraceReferenceDto.Builder()
              .traceId("t1")
              .eventCount(3)
              .lineCount(5)
              .totalMessagesLength(100)
              .messagesHash("aa")
              .build());
      writer.writeTrace(
          new TraceReferenceDto.Builder()
              .traceId("t2")
              .eventCount(4)
              .lineCount(6)
              .totalMessagesLength(200)
              .messagesHash("bb")
              .build());

      ReferenceRunSummaryDto summary = new ReferenceRunSummaryDto();
      summary.setRunId("abc12345");
      summary.setTracesCompleted(2);
      writer.writeSummary(summary);
    }

    List<String> lines = Files.readAllLines(file);
    assertEquals(4, lines.size());
    Gson gson = new Gson();

    ReferenceRunHeaderDto parsedHeader = gson.fromJson(lines.get(0), ReferenceRunHeaderDto.class);
    assertEquals("run", parsedHeader.getRecordType());
    assertEquals(1, parsedHeader.getFormatVersion());
    assertEquals("abc12345", parsedHeader.getRunId());
    assertEquals(42L, parsedHeader.getSeed());
    assertEquals(4223, parsedHeader.getPort());

    TraceReferenceDto parsedFirstTrace = gson.fromJson(lines.get(1), TraceReferenceDto.class);
    assertEquals("trace", parsedFirstTrace.getRecordType());
    assertEquals("t1", parsedFirstTrace.getTraceId());
    assertEquals(3L, parsedFirstTrace.getEventCount());
    assertEquals(5L, parsedFirstTrace.getLineCount());
    assertEquals(100L, parsedFirstTrace.getTotalMessagesLength());
    assertEquals("aa", parsedFirstTrace.getMessagesHash());

    TraceReferenceDto parsedSecondTrace = gson.fromJson(lines.get(2), TraceReferenceDto.class);
    assertEquals("trace", parsedSecondTrace.getRecordType());
    assertEquals("t2", parsedSecondTrace.getTraceId());

    ReferenceRunSummaryDto parsedSummary =
        gson.fromJson(lines.get(3), ReferenceRunSummaryDto.class);
    assertEquals("summary", parsedSummary.getRecordType());
    assertEquals("abc12345", parsedSummary.getRunId());
    assertEquals(2L, parsedSummary.getTracesCompleted());
  }

  @Test
  void createsMissingParentDirectories() throws IOException {
    Path file = tempDir.resolve("nested/dir/reference.jsonl");
    try (ReferenceFileWriter writer = new ReferenceFileWriter(file.toString())) {
      writer.writeTrace(
          new TraceReferenceDto.Builder()
              .traceId("t1")
              .eventCount(1)
              .lineCount(1)
              .totalMessagesLength(1)
              .messagesHash("aa")
              .build());
    }
    assertEquals(1, Files.readAllLines(file).size());
  }
}
