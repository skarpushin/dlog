package org.dlog.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VerifyRunnerTest {

  @TempDir Path tempDir;

  /** Replays the scripted messages and results per trace id. */
  private static final class StubFetcher implements TraceLogFetcher {
    final Map<String, List<String>> traceMessages = new LinkedHashMap<>();
    final Map<String, TraceFetchResult> scriptedResults = new LinkedHashMap<>();
    boolean loginSucceeds = true;
    boolean loginCalled;

    @Override
    public void login() throws IOException {
      loginCalled = true;
      if (!loginSucceeds) {
        throw new DLogAuthenticationException("The server rejected credentials");
      }
    }

    @Override
    public TraceFetchResult fetchTraceEvents(String traceId, Consumer<String> messageConsumer) {
      List<String> messages = traceMessages.get(traceId);
      if (messages != null) {
        messages.forEach(messageConsumer);
        return new TraceFetchResult.Builder().status(TraceFetchResult.Status.FOUND).build();
      }
      return scriptedResults.getOrDefault(
          traceId,
          new TraceFetchResult.Builder().status(TraceFetchResult.Status.NOT_FOUND).build());
    }
  }

  private static TraceReferenceDto referenceOf(
      String traceId, List<String> messages, TraceMetrics metrics) {
    messages.forEach(metrics::update);
    return new TraceReferenceDto.Builder()
        .traceId(traceId)
        .eventCount(metrics.getEventCount())
        .lineCount(0)
        .totalMessagesLength(metrics.getTotalMessagesLength())
        .messagesHash(metrics.messagesHash())
        .build();
  }

  private static TraceReferenceDto referenceOf(String traceId, String... messages) {
    return referenceOf(traceId, List.of(messages), new TraceMetrics());
  }

  /** Writes a reference file containing exactly the given trace records. */
  private String writeReference(String fileName, TraceReferenceDto... traces) throws IOException {
    Path file = tempDir.resolve(fileName);
    try (ReferenceFileWriter writer = new ReferenceFileWriter(file.toString())) {
      writer.writeRunHeader(new ReferenceRunHeaderDto());
      for (TraceReferenceDto trace : traces) {
        writer.writeTrace(trace);
      }
    }
    return file.toString();
  }

  private static VerifyConfig configFor(String path) {
    VerifyConfig config = new VerifyConfig();
    config.setInput(path);
    config.setThreads(2);
    return config;
  }

  @Test
  void allTracesMatchingSucceeds() throws IOException {
    StubFetcher fetcher = new StubFetcher();
    fetcher.traceMessages.put("t1", List.of("hello", "world"));
    fetcher.traceMessages.put("t2", List.of("only one"));
    String input =
        writeReference(
            "ok.jsonl", referenceOf("t1", "hello", "world"), referenceOf("t2", "only one"));

    VerifyResult result = new VerifyRunner(configFor(input), fetcher).run();

    assertTrue(fetcher.loginCalled);
    assertTrue(result.isSuccess());
    assertNull(result.getFailureReason());
    assertEquals(2, result.getTotalTraces());
    assertEquals(2, result.getTracesChecked());
    assertEquals(0, result.getMissingTraces());
    assertEquals(0, result.getEventCountMismatches());
    assertEquals(0, result.getMessagesLengthMismatches());
    assertEquals(0, result.getMessagesHashMismatches());
    assertEquals(0, result.getFetchErrors());
  }

  @Test
  void missingTracesAreCountedWithPercentage() throws IOException {
    StubFetcher fetcher = new StubFetcher();
    fetcher.traceMessages.put("t1", List.of("hello"));
    // "t2" is unknown to the server
    String input =
        writeReference("missing.jsonl", referenceOf("t1", "hello"), referenceOf("t2", "hello"));

    VerifyResult result = new VerifyRunner(configFor(input), fetcher).run();

    assertFalse(result.isSuccess());
    assertEquals(2, result.getTotalTraces());
    assertEquals(1, result.getTracesChecked());
    assertEquals(1, result.getMissingTraces());
    assertEquals("50.0", result.missingPercentage());
    assertEquals(List.of("t2"), result.getSamples().get(VerifyResult.Mismatch.MISSING));
  }

  @Test
  void eventCountMismatchSampleExplainsExpectedAndActual() throws IOException {
    StubFetcher fetcher = new StubFetcher();
    fetcher.traceMessages.put("t1", List.of("hello")); // reference says two events
    String input = writeReference("events.jsonl", referenceOf("t1", "hello", "world"));

    VerifyResult result = new VerifyRunner(configFor(input), fetcher).run();

    assertFalse(result.isSuccess());
    assertEquals(1, result.getEventCountMismatches());
    assertEquals(1, result.getTracesChecked());
    assertTrue(
        result
            .getSamples()
            .get(VerifyResult.Mismatch.EVENTS_COUNT)
            .get(0)
            .startsWith("t1: expected 2 events, got 1"));
  }

  @Test
  void messagesLengthMismatchSampleExplainsExpectedAndActual() throws IOException {
    StubFetcher fetcher = new StubFetcher();
    fetcher.traceMessages.put("t1", List.of("hello!")); // 6 bytes instead of 5
    String input = writeReference("length.jsonl", referenceOf("t1", "hello"));

    VerifyResult result = new VerifyRunner(configFor(input), fetcher).run();

    assertFalse(result.isSuccess());
    // same event count, but the returned message is longer -> length and hash mismatch, count ok
    assertEquals(0, result.getEventCountMismatches());
    assertEquals(1, result.getMessagesLengthMismatches());
    assertEquals(1, result.getMessagesHashMismatches());
    assertTrue(
        result
            .getSamples()
            .get(VerifyResult.Mismatch.MESSAGES_LENGTH)
            .get(0)
            .startsWith("t1: expected 5 bytes, got 6"));
  }

  @Test
  void messagesHashMismatchIsReportedIndependently() throws IOException {
    StubFetcher fetcher = new StubFetcher();
    // same event count and same total bytes as the reference, different content -> only hash
    // differs
    fetcher.traceMessages.put("t1", List.of("abcd", "e"));
    String input = writeReference("hash.jsonl", referenceOf("t1", "abc", "de"));

    VerifyResult result = new VerifyRunner(configFor(input), fetcher).run();

    assertFalse(result.isSuccess());
    assertEquals(1, result.getTracesChecked());
    assertEquals(0, result.getEventCountMismatches());
    assertEquals(0, result.getMessagesLengthMismatches());
    assertEquals(1, result.getMessagesHashMismatches());
    assertEquals(List.of("t1"), result.getSamples().get(VerifyResult.Mismatch.MESSAGES_HASH));
  }

  @Test
  void oneDroppedEventHitsAllThreeCountersAtOnce() throws IOException {
    StubFetcher fetcher = new StubFetcher();
    fetcher.traceMessages.put("t1", List.of("hello")); // server lost the second event
    String input = writeReference("dropped.jsonl", referenceOf("t1", "hello", "world"));

    VerifyResult result = new VerifyRunner(configFor(input), fetcher).run();

    assertFalse(result.isSuccess());
    assertEquals(1, result.getEventCountMismatches());
    assertEquals(1, result.getMessagesLengthMismatches());
    assertEquals(1, result.getMessagesHashMismatches());
    assertEquals(0, result.getMissingTraces());
    assertEquals(1, result.getTracesChecked());
  }

  @Test
  void fetchErrorsAreCountedSeparatelyAndFailTheRun() throws IOException {
    StubFetcher fetcher = new StubFetcher();
    fetcher.traceMessages.put("t1", List.of("hello"));
    fetcher.scriptedResults.put(
        "t2",
        new TraceFetchResult.Builder()
            .status(TraceFetchResult.Status.ERROR)
            .errorMessage("HTTP 500")
            .build());
    String input =
        writeReference("errors.jsonl", referenceOf("t1", "hello"), referenceOf("t2", "hello"));

    VerifyResult result = new VerifyRunner(configFor(input), fetcher).run();

    assertFalse(result.isSuccess());
    assertEquals(1, result.getTracesChecked());
    assertEquals(1, result.getFetchErrors());
    assertEquals(0, result.getMissingTraces());
    List<String> samples = result.getSamples().get(VerifyResult.Mismatch.FETCH_ERRORS);
    assertEquals(1, samples.size());
    assertTrue(samples.get(0).startsWith("t2: HTTP 500"));
  }

  @Test
  void emptyReferenceFileSucceeds() throws IOException {
    StubFetcher fetcher = new StubFetcher();
    String input = writeReference("empty.jsonl");

    VerifyResult result = new VerifyRunner(configFor(input), fetcher).run();

    assertTrue(result.isSuccess());
    assertEquals(0, result.getTotalTraces());
    assertEquals(0, result.getTracesChecked());
    assertEquals("0.0", result.missingPercentage());
  }

  @Test
  void malformedReferenceLinesAreOnlyAWarning() throws IOException {
    StubFetcher fetcher = new StubFetcher();
    fetcher.traceMessages.put("t1", List.of("hello"));
    Path file = tempDir.resolve("messy.jsonl");
    Gson gson = new Gson();
    List<String> lines = new ArrayList<>();
    lines.add("garbage line");
    lines.add(gson.toJson(referenceOf("t1", "hello")));
    Files.write(file, lines, StandardCharsets.UTF_8);

    VerifyResult result = new VerifyRunner(configFor(file.toString()), fetcher).run();

    assertTrue(result.isSuccess());
    assertEquals(1, result.getTotalTraces());
    assertEquals(1, result.getMalformedReferenceLines());
  }

  @Test
  void missingReferenceFileFailsTheRun() {
    StubFetcher fetcher = new StubFetcher();
    VerifyConfig config = configFor(tempDir.resolve("does-not-exist.jsonl").toString());

    VerifyResult result = new VerifyRunner(config, fetcher).run();

    assertFalse(result.isSuccess());
    assertNotNull(result.getFailureReason());
    assertTrue(result.getFailureReason().contains("Cannot read reference file"));
    assertFalse(fetcher.loginCalled);
  }

  @Test
  void failedLoginFailsTheRun() throws IOException {
    StubFetcher fetcher = new StubFetcher();
    fetcher.loginSucceeds = false;
    String input = writeReference("auth.jsonl", referenceOf("t1", "hello"));

    VerifyResult result = new VerifyRunner(configFor(input), fetcher).run();

    assertFalse(result.isSuccess());
    assertNotNull(result.getFailureReason());
    assertTrue(result.getFailureReason().contains("Cannot log in"));
    assertEquals(0, result.getTotalTraces());
  }
}
