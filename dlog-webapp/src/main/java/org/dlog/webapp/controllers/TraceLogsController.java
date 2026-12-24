package org.dlog.webapp.controllers;

import com.google.common.base.Preconditions;
import com.google.gson.Gson;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.TraceEventsEnricher;
import org.dlog.webapp.security.DLogRoles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.annotation.Secured;
import org.springframework.stereotype.Controller;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.summerb.security.api.Roles;

/**
 * Exposes a read-only JSON API for retrieving stored log events of a single trace.
 *
 * <p>{@code GET /api/traces/{traceId}/logs} streams the trace's events as newline-delimited JSON
 * (one JSON object per line, UTF-8, content type {@code application/x-ndjson}), which mirrors the
 * storage format and lets clients like the {@code dlog-resilience} verify mode consume traces event
 * by event without loading a whole trace into memory. Each line is pumped from storage exactly as
 * persisted, with no deserialization or re-serialization round trip. Events are streamed in the
 * order they were persisted, so clients must not rely on ordering within the same millisecond.
 *
 * <p>{@code GET /api/traces/{traceId}/events} streams the same events the way the trace page
 * renders them: an exception that has own code frames gets its filtered stack trace attached, see
 * {@link TraceEventsEnricher}. Events without exceptions come out exactly as persisted, like in the
 * first endpoint.
 *
 * <p>A trace that has no stored events (unknown id or empty file) yields {@code 404} with a JSON
 * error body. Emptiness is detected with a cheap probe pass before the response body is streamed.
 */
@Controller
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG})
public class TraceLogsController {
  private final Logger log = LoggerFactory.getLogger(getClass());

  public static final String NDJSON_CONTENT_TYPE = "application/x-ndjson";

  private final LogLinesIoService logLinesIoService;
  private final SpanRowService spanRowService;
  private final TraceEventsEnricher traceEventsEnricher;
  private final Gson gson;

  public TraceLogsController(
      LogLinesIoService logLinesIoService,
      SpanRowService spanRowService,
      TraceEventsEnricher traceEventsEnricher,
      Gson gson) {
    this.logLinesIoService = logLinesIoService;
    this.spanRowService = spanRowService;
    this.traceEventsEnricher = traceEventsEnricher;
    this.gson = gson;
  }

  /** Streams the events exactly as stored, for clients that read the storage format. */
  @GetMapping("/api/traces/{traceId}/logs")
  public void getTraceLogs(@PathVariable("traceId") String traceId, HttpServletResponse response)
      throws IOException {
    streamTrace(traceId, response, UnaryOperator.identity());
  }

  /** Streams the events for rendering, with the filtered stack trace of each exception attached. */
  @GetMapping("/api/traces/{traceId}/events")
  public void getTraceEvents(@PathVariable("traceId") String traceId, HttpServletResponse response)
      throws IOException {
    streamTrace(traceId, response, traceEventsEnricher::enrich);
  }

  private void streamTrace(
      String traceId, HttpServletResponse response, UnaryOperator<String> lineProcessor)
      throws IOException {
    Preconditions.checkArgument(StringUtils.hasText(traceId), "Trace ID required");

    Long bucketMillis = spanRowService.findTraceBucket(traceId);
    if (bucketMillis == null || !hasAnyEvents(traceId, bucketMillis)) {
      respondNotFound(response, gson, traceId);
      return;
    }

    response.setContentType(NDJSON_CONTENT_TYPE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    PrintWriter out = response.getWriter();
    logLinesIoService.pumpJson(
        traceId,
        bucketMillis,
        json -> {
          out.println(lineProcessor.apply(json));
          return true;
        });
    out.flush();
    if (out.checkError()) {
      // Client went away mid-stream - nothing else we can do about it
      log.debug("Client disconnected while streaming trace {}", traceId);
    }
  }

  /**
   * Performs a probe pass which reads at most one line to decide between "trace exists" and
   * "nothing stored".
   */
  private boolean hasAnyEvents(String traceId, long bucketMillis) {
    AtomicBoolean found = new AtomicBoolean(false);
    logLinesIoService.pumpJson(
        traceId,
        bucketMillis,
        json -> {
          found.set(true);
          return false;
        });
    return found.get();
  }

  private void respondNotFound(HttpServletResponse response, Gson gson, String traceId)
      throws IOException {
    response.setStatus(HttpServletResponse.SC_NOT_FOUND);
    response.setContentType("application/json");
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response
        .getWriter()
        .println(
            "{\"error\":\"Trace not found or has no events\",\"traceId\":"
                + gson.toJson(traceId)
                + "}");
  }
}
