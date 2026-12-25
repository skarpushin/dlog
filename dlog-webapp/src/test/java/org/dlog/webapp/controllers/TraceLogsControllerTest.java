package org.dlog.webapp.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.db.rows.OwnCodePackageRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.logs_persister.impl.ExceptionHashCalculatorImpl;
import org.dlog.webapp.logs_persister.impl.OwnCodePackagesImpl;
import org.dlog.webapp.logs_persister.impl.TraceEventsEnricherImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

class TraceLogsControllerTest {

  private static final long BUCKET_MILLIS = Instant.parse("2025-01-02T03:04:05Z").toEpochMilli();
  private final Gson gson = new Gson();
  private final SpanRowService spanRowService = mock(SpanRowService.class);
  private final StubLogLinesIoService logLinesIoService = new StubLogLinesIoService();
  private final OwnCodePackageRowService ownCodePackageRowService =
      mock(OwnCodePackageRowService.class);
  private final TraceLogsController controller =
      new TraceLogsController(
          logLinesIoService,
          spanRowService,
          new TraceEventsEnricherImpl(
              new ExceptionHashCalculatorImpl(),
              new OwnCodePackagesImpl(
                  ownCodePackageRowService,
                  System::currentTimeMillis,
                  OwnCodePackages.REFRESH_INTERVAL),
              gson),
          gson);

  @BeforeEach
  void setUp() {
    when(spanRowService.findTraceBucket(anyString())).thenReturn(BUCKET_MILLIS);
    OwnCodePackageRow ownCodePackage = new OwnCodePackageRow();
    ownCodePackage.setBasePackage("com.acme.");
    when(ownCodePackageRowService.findAll()).thenReturn(List.of(ownCodePackage));
  }

  /**
   * Serves stored JSON lines from an in-memory map; unknown ids pump nothing, like the file impl.
   */
  private static final class StubLogLinesIoService implements LogLinesIoService {
    private final Gson gson = new Gson();
    final Map<TraceBucket, List<String>> traces = new LinkedHashMap<>();
    final List<TraceBucket> pumpRequests = new ArrayList<>();

    private record TraceBucket(String traceId, long bucketMillis) {}

    @Override
    public void persistLogEvent(LogEventData dto, long bucketMillis) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void persistLogEvents(Collection<LogEventData> events, long bucketMillis) {
      throw new UnsupportedOperationException();
    }

    @Override
    public long delete(String traceId, long bucketMillis) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void pumpJson(String traceId, long bucketMillis, Function<String, Boolean> consumer) {
      TraceBucket key = new TraceBucket(traceId, bucketMillis);
      pumpRequests.add(key);
      List<String> lines = traces.get(key);
      if (lines == null) {
        return;
      }
      for (String line : lines) {
        if (!consumer.apply(line)) {
          return;
        }
      }
    }

    @Override
    public void pump(String traceId, long bucketMillis, Function<LogEventData, Boolean> consumer) {
      // not used by the controller; implemented like the file impl - on top of pumpJson
      pumpJson(
          traceId, bucketMillis, line -> consumer.apply(gson.fromJson(line, LogEventData.class)));
    }

    @Override
    public void deleteAll() {
      throw new UnsupportedOperationException();
    }
  }

  /** Builds a stored line the way the file impl persists it: Gson-serialized event. */
  private String storedLine(String traceId, String message) {
    LogEventData event = new LogEventData();
    event.setTraceId(traceId);
    event.setMessage(message);
    event.setSeverity("INFO");
    return gson.toJson(event);
  }

  /** Builds a stored line of an event that carries exceptions. */
  private String storedLineWithExceptions(String traceId, ExceptionDescription... exceptionsChain) {
    LogEventData event = new LogEventData();
    event.setTraceId(traceId);
    event.setMessage("failed");
    event.setExceptionsChain(exceptionsChain);
    return gson.toJson(event);
  }

  private static ExceptionDescription exception(StackTraceRow... stackTrace) {
    ExceptionDescription ret = new ExceptionDescription();
    ret.setExceptionClass("java.lang.RuntimeException");
    ret.setStackTrace(stackTrace);
    return ret;
  }

  private static StackTraceRow frame(String className, int lineNumber) {
    StackTraceRow ret = new StackTraceRow();
    ret.setClassName(className);
    ret.setMethodName("call");
    ret.setFileName("Source.java");
    ret.setLineNumber(lineNumber);
    return ret;
  }

  /** The bucket of the trace in this test: every stored line belongs to {@link #BUCKET_MILLIS}. */
  private static StubLogLinesIoService.TraceBucket bucket(String traceId) {
    return new StubLogLinesIoService.TraceBucket(traceId, BUCKET_MILLIS);
  }

  private void stored(String traceId, List<String> lines) {
    logLinesIoService.traces.put(bucket(traceId), lines);
  }

  private static List<String> linesOf(MockHttpServletResponse response) throws Exception {
    return response.getContentAsString(StandardCharsets.UTF_8).lines().toList();
  }

  /** Returns the given exception of the served event line, read as JSON. */
  private static JsonObject servedException(String servedLine, int index) {
    return JsonParser.parseString(servedLine)
        .getAsJsonObject()
        .getAsJsonArray("exceptionsChain")
        .get(index)
        .getAsJsonObject();
  }

  /**
   * The events endpoint serves what the trace page renders: every exception with its title and its
   * stack trace as text, an exception with own and other frames with the own ones attached, and an
   * event the enrichment does not touch exactly as stored.
   */
  @Test
  void eventsEndpointServesTheFilteredExceptions() throws Exception {
    // GIVEN
    String mixed =
        storedLineWithExceptions(
            "trace-e",
            exception(frame("lib.Boot", 7), frame("com.acme.Foo", 10), frame("lib.Call", 20)),
            exception(frame("lib.Io", 9)));
    String plain = storedLine("trace-e", "no exceptions");
    String ownFramesOnly =
        storedLineWithExceptions("trace-e", exception(frame("com.acme.Foo", 30)));
    stored("trace-e", List.of(mixed, plain, ownFramesOnly));
    MockHttpServletResponse response = new MockHttpServletResponse();

    // WHEN
    controller.getTraceEvents("trace-e", response);

    // THEN
    assertEquals(200, response.getStatus());
    assertTrue(response.getContentType().startsWith(TraceLogsController.NDJSON_CONTENT_TYPE));
    List<String> lines = linesOf(response);
    assertEquals(3, lines.size());
    // the served line read as the page reads it: the exception thrown ...
    JsonObject served = servedException(lines.get(0), 0);
    assertEquals("java.lang.RuntimeException: ", served.get("title").getAsString());
    assertEquals(
        "    at lib.Boot.call(Source.java:7)\n"
            + "    at com.acme.Foo.call(Source.java:10)\n"
            + "    at lib.Call.call(Source.java:20)\n",
        served.get("stackTraceText").getAsString());
    assertEquals(
        "    at com.acme.Foo.call(Source.java:10)\n",
        served.get("filteredStackTraceText").getAsString());
    // ... and the exception it was thrown with
    JsonObject servedCause = servedException(lines.get(0), 1);
    assertEquals("Caused by: java.lang.RuntimeException: ", servedCause.get("title").getAsString());
    assertEquals(
        "    at lib.Io.call(Source.java:9)\n", servedCause.get("stackTraceText").getAsString());
    assertFalse(servedCause.has("filteredStackTraceText"));
    assertEquals(plain, lines.get(1));
    assertFalse(servedException(lines.get(2), 0).has("filteredStackTraceText"));
  }

  /** The stored-events endpoint stays a mirror of the storage, exceptions included. */
  @Test
  void logsEndpointServesEventsWithExceptionsVerbatim() throws Exception {
    String withOwnFrames =
        storedLineWithExceptions(
            "trace-v", exception(frame("lib.Boot", 7), frame("com.acme.Foo", 10)));
    stored("trace-v", List.of(withOwnFrames));
    MockHttpServletResponse response = new MockHttpServletResponse();

    controller.getTraceLogs("trace-v", response);

    assertEquals(List.of(withOwnFrames), linesOf(response));
  }

  @Test
  void eventsOfUnknownTraceYield404() throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();

    controller.getTraceEvents("nosuchtrace", response);

    assertEquals(404, response.getStatus());
    assertTrue(response.getContentAsString(StandardCharsets.UTF_8).contains("error"));
    // only the probe pump ran - no streaming pass
    assertEquals(List.of(bucket("nosuchtrace")), logLinesIoService.pumpRequests);
  }

  @Test
  void eventsEndpointRejectsBlankTraceId() {
    assertThrows(
        IllegalArgumentException.class,
        () -> controller.getTraceEvents(" ", new MockHttpServletResponse()));
  }

  @Test
  void streamsEventsAsNdjson() throws Exception {
    List<String> stored = List.of(storedLine("trace1", "first"), storedLine("trace1", "second"));
    logLinesIoService.traces.put(bucket("trace1"), stored);
    MockHttpServletResponse response = new MockHttpServletResponse();

    controller.getTraceLogs("trace1", response);

    assertEquals(200, response.getStatus());
    // charset is appended to the content type because UTF-8 is set explicitly
    assertTrue(response.getContentType().startsWith(TraceLogsController.NDJSON_CONTENT_TYPE));
    // lines must come out verbatim, exactly as stored
    List<String> lines = response.getContentAsString(StandardCharsets.UTF_8).lines().toList();
    assertEquals(stored, lines);
    assertEquals("first", gson.fromJson(lines.get(0), LogEventData.class).getMessage());
    assertEquals("second", gson.fromJson(lines.get(1), LogEventData.class).getMessage());
    assertEquals("trace1", gson.fromJson(lines.get(1), LogEventData.class).getTraceId());
  }

  @Test
  void streamsStoredJsonVerbatimWithoutReserialization() throws Exception {
    // Field order and spacing deliberately differ from what Gson would produce
    String stored =
        "{\"severity\":\"INFO\" ,  \"message\":\"first\",\"traceId\":\"trace9\",\"timeStamp\":42}";
    logLinesIoService.traces.put(bucket("trace9"), List.of(stored));
    MockHttpServletResponse response = new MockHttpServletResponse();

    controller.getTraceLogs("trace9", response);

    assertEquals(
        List.of(stored), response.getContentAsString(StandardCharsets.UTF_8).lines().toList());
  }

  @Test
  void unknownTraceYields404WithJsonErrorBody() throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();

    controller.getTraceLogs("nosuchtrace", response);

    assertEquals(404, response.getStatus());
    String body = response.getContentAsString(StandardCharsets.UTF_8);
    assertTrue(body.contains("nosuchtrace"));
    assertTrue(body.contains("error"));
    // only the probe pump ran - no streaming pass
    assertEquals(List.of(bucket("nosuchtrace")), logLinesIoService.pumpRequests);
  }

  @Test
  void traceWithoutEventsYields404() throws Exception {
    logLinesIoService.traces.put(bucket("empty1"), List.of());
    MockHttpServletResponse response = new MockHttpServletResponse();

    controller.getTraceLogs("empty1", response);

    assertEquals(404, response.getStatus());
  }

  @Test
  void readsSingleBucketForProbeAndStreaming() throws Exception {
    String stored = storedLine("trace-single", "single bucket");
    logLinesIoService.traces.put(bucket("trace-single"), List.of(stored));
    MockHttpServletResponse response = new MockHttpServletResponse();

    controller.getTraceLogs("trace-single", response);

    assertEquals(200, response.getStatus());
    assertEquals(
        List.of(stored), response.getContentAsString(StandardCharsets.UTF_8).lines().toList());
    assertEquals(
        List.of(bucket("trace-single"), bucket("trace-single")), logLinesIoService.pumpRequests);
  }

  @Test
  void missingBucketYields404WithoutPumping() throws Exception {
    when(spanRowService.findTraceBucket("trace-without-bucket")).thenReturn(null);
    MockHttpServletResponse response = new MockHttpServletResponse();

    controller.getTraceLogs("trace-without-bucket", response);

    assertEquals(404, response.getStatus());
    assertTrue(logLinesIoService.pumpRequests.isEmpty());
  }

  @Test
  void blankTraceIdIsRejected() {
    MockHttpServletResponse response = new MockHttpServletResponse();

    assertThrows(IllegalArgumentException.class, () -> controller.getTraceLogs(" ", response));
  }
}
