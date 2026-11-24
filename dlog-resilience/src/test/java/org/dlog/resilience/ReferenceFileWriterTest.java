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
      ReferenceRunHeader header = new ReferenceRunHeader();
      header.setRunId("abc12345");
      header.setSeed(42);
      header.setPort(4223);
      writer.writeRunHeader(header);

      writer.writeTrace(new TraceReference("t1", 3, 5, 100, "aa"));
      writer.writeTrace(new TraceReference("t2", 4, 6, 200, "bb"));

      ReferenceRunSummary summary = new ReferenceRunSummary();
      summary.setRunId("abc12345");
      summary.setTracesCompleted(2);
      writer.writeSummary(summary);
    }

    List<String> lines = Files.readAllLines(file);
    assertEquals(4, lines.size());
    Gson gson = new Gson();

    ReferenceRunHeader parsedHeader = gson.fromJson(lines.get(0), ReferenceRunHeader.class);
    assertEquals("run", parsedHeader.getRecordType());
    assertEquals(1, parsedHeader.getFormatVersion());
    assertEquals("abc12345", parsedHeader.getRunId());
    assertEquals(42L, parsedHeader.getSeed());
    assertEquals(4223, parsedHeader.getPort());

    TraceReference parsedFirstTrace = gson.fromJson(lines.get(1), TraceReference.class);
    assertEquals("trace", parsedFirstTrace.getRecordType());
    assertEquals("t1", parsedFirstTrace.getTraceId());
    assertEquals(3L, parsedFirstTrace.getEventCount());
    assertEquals(5L, parsedFirstTrace.getLineCount());
    assertEquals(100L, parsedFirstTrace.getTotalMessagesLength());
    assertEquals("aa", parsedFirstTrace.getMessagesHash());

    TraceReference parsedSecondTrace = gson.fromJson(lines.get(2), TraceReference.class);
    assertEquals("trace", parsedSecondTrace.getRecordType());
    assertEquals("t2", parsedSecondTrace.getTraceId());

    ReferenceRunSummary parsedSummary = gson.fromJson(lines.get(3), ReferenceRunSummary.class);
    assertEquals("summary", parsedSummary.getRecordType());
    assertEquals("abc12345", parsedSummary.getRunId());
    assertEquals(2L, parsedSummary.getTracesCompleted());
  }

  @Test
  void createsMissingParentDirectories() throws IOException {
    Path file = tempDir.resolve("nested/dir/reference.jsonl");
    try (ReferenceFileWriter writer = new ReferenceFileWriter(file.toString())) {
      writer.writeTrace(new TraceReference("t1", 1, 1, 1, "aa"));
    }
    assertEquals(1, Files.readAllLines(file).size());
  }
}
