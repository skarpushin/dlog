package org.dlog.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SubmissionWorkerTest {

  @TempDir Path tempDir;

  private static GeneratorConfig tinyConfig() {
    GeneratorConfig config = new GeneratorConfig();
    config.setMaxEvents(5);
    config.setMaxMessageBytes(50);
    config.setExceptionRate(0.5);
    return config;
  }

  /** Returns a distinct reference per trace without touching the logging pipeline. */
  private static class StubGenerator extends TraceGenerator {
    private int traces;

    StubGenerator() {
      super(tinyConfig(), new Random(1L));
    }

    @Override
    public TraceReferenceDto generateTrace() {
      return referenceOf("trace-" + traces++);
    }
  }

  /** Requests a graceful stop while its first trace is still in flight. */
  private static class StopRequestingGenerator extends TraceGenerator {
    private final GenerationControl control;

    StopRequestingGenerator(GenerationControl control) {
      super(tinyConfig(), new Random(1L));
      this.control = control;
    }

    @Override
    public TraceReferenceDto generateTrace() {
      control.requestStop();
      return referenceOf("trace-0");
    }
  }

  /** A reference with fixed counters for a trace of the given id. */
  private static TraceReferenceDto referenceOf(String traceId) {
    return new TraceReferenceDto.Builder()
        .traceId(traceId)
        .eventCount(1)
        .lineCount(1)
        .totalMessagesLength(10)
        .messagesHash("aa")
        .build();
  }

  /** Its generation always fails. */
  private static class FailingGenerator extends TraceGenerator {
    FailingGenerator() {
      super(tinyConfig(), new Random(1L));
    }

    @Override
    public TraceReferenceDto generateTrace() {
      throw new IllegalStateException("pipeline broken");
    }
  }

  private static List<TraceReferenceDto> readTraceRecords(Path file) throws IOException {
    Gson gson = new Gson();
    List<TraceReferenceDto> references = new ArrayList<>();
    for (String line : Files.readAllLines(file)) {
      references.add(gson.fromJson(line, TraceReferenceDto.class));
    }
    return references;
  }

  @Test
  void generatesExactTraceQuota() throws IOException {
    Path file = tempDir.resolve("reference.jsonl");
    GenerationControl control = new GenerationControl(0, 3);
    TraceGenerator generator = new TraceGenerator(tinyConfig(), new Random(1L));
    try (ReferenceFileWriter writer = new ReferenceFileWriter(file.toString())) {
      new SubmissionWorker(generator, writer, control, "worker-0").run();
    }

    List<TraceReferenceDto> references = readTraceRecords(file);
    assertEquals(3, references.size());
    assertEquals(3L, control.getCompletedTraces());
    assertFalse(control.isFailed());
    assertEquals(3, references.stream().map(TraceReferenceDto::getTraceId).distinct().count());
    for (TraceReferenceDto reference : references) {
      assertEquals("trace", reference.getRecordType());
      assertTrue(reference.getEventCount() >= 1);
      assertEquals(64, reference.getMessagesHash().length());
    }
  }

  @Test
  void stopsAtTraceBoundaryWhenStopRequested() throws IOException {
    Path file = tempDir.resolve("reference.jsonl");
    GenerationControl control = new GenerationControl(0, 0);
    try (ReferenceFileWriter writer = new ReferenceFileWriter(file.toString())) {
      new SubmissionWorker(new StopRequestingGenerator(control), writer, control, "worker-0").run();
    }

    List<TraceReferenceDto> references = readTraceRecords(file);
    assertEquals(1, references.size(), "the trace in flight when stop was requested finishes");
    assertEquals(1L, control.getCompletedTraces());
    assertTrue(control.isStopRequested());
    assertFalse(control.isFailed());
  }

  @Test
  void marksRunFailedWhenReferenceFileCannotBeWritten() throws IOException {
    Path file = tempDir.resolve("reference.jsonl");
    GenerationControl control = new GenerationControl(0, 1);
    ReferenceFileWriter writer = new ReferenceFileWriter(file.toString());
    writer.close(); // a closed writer cannot accept records
    new SubmissionWorker(new StubGenerator(), writer, control, "worker-0").run();

    assertTrue(control.isFailed());
    assertTrue(control.getErrors().get(0).contains("reference file"));
  }

  @Test
  void marksRunFailedWhenGenerationFails() throws IOException {
    Path file = tempDir.resolve("reference.jsonl");
    GenerationControl control = new GenerationControl(0, 1);
    try (ReferenceFileWriter writer = new ReferenceFileWriter(file.toString())) {
      new SubmissionWorker(new FailingGenerator(), writer, control, "worker-0").run();
    }

    assertTrue(control.isFailed());
    assertTrue(Files.readString(file).isEmpty());
    assertTrue(control.getErrors().get(0).contains("generation failed"));
    assertTrue(control.getErrors().get(0).contains("pipeline broken"));
  }
}
