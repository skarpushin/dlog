package org.dlog.webapp.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

class TraceLogsControllerTest {

  private static final long BUCKET_MILLIS = Instant.parse("2025-01-02T03:04:05Z").toEpochMilli();
  private final Gson gson = new Gson();
  private final SpanRowService spanRowService = mock(SpanRowService.class);
  private final StubLogLinesIoService logLinesIoService = new StubLogLinesIoService();
  private final TraceLogsController controller =
      new TraceLogsController(logLinesIoService, spanRowService, gson);

  @BeforeEach
  void setUp() {
    when(spanRowService.findTraceBucket(anyString())).thenReturn(BUCKET_MILLIS);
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

  @Test
  void streamsEventsAsNdjson() throws Exception {
    List<String> stored = List.of(storedLine("trace1", "first"), storedLine("trace1", "second"));
    logLinesIoService.traces.put(
        new StubLogLinesIoService.TraceBucket("trace1", BUCKET_MILLIS), stored);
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
    logLinesIoService.traces.put(
        new StubLogLinesIoService.TraceBucket("trace9", BUCKET_MILLIS), List.of(stored));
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
    assertEquals(
        List.of(new StubLogLinesIoService.TraceBucket("nosuchtrace", BUCKET_MILLIS)),
        logLinesIoService.pumpRequests);
  }

  @Test
  void traceWithoutEventsYields404() throws Exception {
    logLinesIoService.traces.put(
        new StubLogLinesIoService.TraceBucket("empty1", BUCKET_MILLIS), List.of());
    MockHttpServletResponse response = new MockHttpServletResponse();

    controller.getTraceLogs("empty1", response);

    assertEquals(404, response.getStatus());
  }

  @Test
  void readsSingleBucketForProbeAndStreaming() throws Exception {
    String stored = storedLine("trace-single", "single bucket");
    logLinesIoService.traces.put(
        new StubLogLinesIoService.TraceBucket("trace-single", BUCKET_MILLIS), List.of(stored));
    MockHttpServletResponse response = new MockHttpServletResponse();

    controller.getTraceLogs("trace-single", response);

    assertEquals(200, response.getStatus());
    assertEquals(
        List.of(stored), response.getContentAsString(StandardCharsets.UTF_8).lines().toList());
    assertEquals(
        List.of(
            new StubLogLinesIoService.TraceBucket("trace-single", BUCKET_MILLIS),
            new StubLogLinesIoService.TraceBucket("trace-single", BUCKET_MILLIS)),
        logLinesIoService.pumpRequests);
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
