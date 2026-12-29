package org.dlog.webapp.controllers;

import com.google.common.base.Preconditions;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.security.DLogRoles;
import org.dlog.webapp.traces.PrintWriterWrapper;
import org.dlog.webapp.traces.RawTraceRenderer;
import org.dlog.webapp.utils.TimeZones;
import org.springframework.security.access.annotation.Secured;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.security.api.Roles;

/**
 * Serves the pages of a trace and of a span. The HTML page loads its events through the events API,
 * and the {@code raw} pages carry the same trace as plain text, see {@link RawTraceRenderer}.
 */
@Controller
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG_READ})
public class TraceController {
  private final SpanRowService spanRowService;
  private final RawTraceRenderer rawTraceRenderer;
  private final OrderBy orderByStartedAt;

  public TraceController(SpanRowService spanRowService, RawTraceRenderer rawTraceRenderer) {
    this.spanRowService = spanRowService;
    this.rawTraceRenderer = rawTraceRenderer;
    this.orderByStartedAt = spanRowService.orderBy(SpanRow::getStartedAt).asc();
  }

  /**
   * Renders the HTML-based view of the trace contents. The timezone needed by the page is provided
   * by {@code BaseControllerAdvice}.
   */
  @GetMapping("/trace/{traceId}")
  public String traceView(@PathVariable("traceId") String traceId, Model model) {
    Preconditions.checkArgument(StringUtils.hasText(traceId), "Trace ID required");
    model.addAttribute("traceId", traceId);
    model.addAttribute("focusSpanId", null);
    model.addAttribute("recursive", false);
    model.addAttribute("action", resolveRootSpanAction(traceId));
    return "trace";
  }

  /**
   * Renders the HTML-based view of the span contents. Resolves the trace this span belongs to; when
   * there is no SpanRow for the given id, the view falls back to spans which refer to it as parent,
   * mirroring the resolution logic of {@link RawTraceRenderer#renderSpan}.
   */
  @GetMapping("/span/{spanId}")
  public String spanView(
      @PathVariable("spanId") String spanId,
      @RequestParam(name = "recursive", defaultValue = "false") boolean recursive,
      Model model) {
    Preconditions.checkArgument(StringUtils.hasText(spanId), "Span ID required");
    SpanRow spanRow = resolveSpanRow(spanId);
    model.addAttribute("traceId", spanRow == null ? null : spanRow.getTraceId());
    model.addAttribute("focusSpanId", spanId);
    model.addAttribute("recursive", recursive);
    model.addAttribute("action", spanRow == null ? null : spanRow.getAction());
    model.addAttribute("focusUserId", spanRow == null ? null : spanRow.getUserId());
    model.addAttribute("focusIp", spanRow == null ? null : spanRow.getIp());
    return "trace";
  }

  /** Writes the trace as plain text. */
  @GetMapping("/trace/{traceId}/raw")
  public void getTraceRaw(
      @PathVariable("traceId") String traceId,
      HttpServletResponse response,
      @CookieValue(name = TimeZones.COOKIE_NAME, required = false) String timezoneCookie)
      throws IOException {
    Preconditions.checkArgument(StringUtils.hasText(traceId), "Trace ID required");

    PrintWriterWrapper out = plainTextResponse(response);
    rawTraceRenderer.renderTrace(traceId, out, TimeZones.resolve(timezoneCookie));
  }

  /** Writes the span as plain text, together with its child spans when requested. */
  @GetMapping("/span/{spanId}/raw")
  public void getSpanRaw(
      @PathVariable("spanId") String spanId,
      HttpServletResponse response,
      @RequestParam(name = "recursive", defaultValue = "false") boolean recursive,
      @CookieValue(name = TimeZones.COOKIE_NAME, required = false) String timezoneCookie)
      throws IOException {
    Preconditions.checkArgument(StringUtils.hasText(spanId), "Span ID required");

    PrintWriterWrapper out = plainTextResponse(response);
    rawTraceRenderer.renderSpan(spanId, recursive, out, TimeZones.resolve(timezoneCookie));
  }

  private static PrintWriterWrapper plainTextResponse(HttpServletResponse response)
      throws IOException {
    response.setContentType("text/plain; charset=UTF-8");
    response.setCharacterEncoding("UTF-8");
    return new PrintWriterWrapper(response.getWriter());
  }

  private SpanRow resolveSpanRow(String spanId) {
    SpanRow spanRow = spanRowService.findById(spanId);
    if (spanRow != null) {
      return spanRow;
    }
    // Fallback for case when there is no SpanRow for given ID, but spans refer to it as parent
    List<SpanRow> directChildren =
        spanRowService.query().eq(SpanRow::getParentSpanId, spanId).findAll(orderByStartedAt);
    return directChildren.stream().findFirst().orElse(null);
  }

  private String resolveRootSpanAction(String traceId) {
    // root spans have no parent span (NULL parentSpanId); take the earliest one like the index does
    return spanRowService
        .query()
        .eq(SpanRow::getTraceId, traceId)
        .isNull(SpanRow::getParentSpanId)
        .findAll(orderByStartedAt)
        .stream()
        .map(SpanRow::getAction)
        .filter(StringUtils::hasText)
        .findFirst()
        .orElse(null);
  }
}
