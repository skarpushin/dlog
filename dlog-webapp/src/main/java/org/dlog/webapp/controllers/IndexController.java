package org.dlog.webapp.controllers;

import com.google.common.base.Preconditions;
import jakarta.servlet.http.HttpServletResponse;
import java.io.PrintWriter;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.Stack;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.config.DLogRoles;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.utils.PrintWriterSkipNulls;
import org.dlog.webapp.utils.TimeZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.annotation.Secured;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.easycrud.query.Query;
import org.summerb.easycrud.tools.EasyCrudDtoUtils;
import org.summerb.security.api.Roles;
import org.summerb.utils.easycrud.api.dto.PagerParams;
import org.summerb.utils.easycrud.api.dto.PaginatedList;

/**
 * I know this is just plain old MVC controller. At some point when there will be a real need, we'll
 * develop som modern UI for it. For now (MVP phase) this seem to be sufficient.
 */
@Controller
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG})
public class IndexController {
  private final Logger log = LoggerFactory.getLogger(getClass());

  private static final DateTimeFormatter DATE_TIME_FORMAT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
  public static final DateTimeFormatter DATE_TIME_W_SECONDS_FORMAT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

  private final SpanRowService spanRowService;
  private final LogLinesIoService logLinesIoService;
  private final OrderBy orderByStartedAt;

  public IndexController(SpanRowService spanRowService, LogLinesIoService logLinesIoService) {
    this.spanRowService = spanRowService;
    this.logLinesIoService = logLinesIoService;

    orderByStartedAt = spanRowService.orderBy(SpanRow::getStartedAt).asc();
  }

  @GetMapping("/")
  public String index(
      Model model,
      @CookieValue(name = TimeZones.COOKIE_NAME, required = false) String timezoneCookie,
      @RequestParam(name = "from-datetime", required = false) String fromDateTimeStr,
      @RequestParam(name = "till-datetime", required = false) String tillDateTimeStr,
      @RequestParam(name = "user", required = false) String filterByUser,
      @RequestParam(name = "service", required = false) String filterByService,
      @RequestParam(name = "action", required = false) String filterByAction,
      @RequestParam(name = "show-non-root-spans", required = false) boolean showNonRootSpans,
      @RequestParam(name = "only-exceptions", required = false) boolean onlyExceptions,
      @RequestParam(name = "show-no-trace-id", required = false) boolean showNoTraceId,
      @RequestParam(name = "log-contains", required = false) String filterByLogContains,
      @RequestParam(name = "offset", required = false) Integer offset,
      @RequestParam(name = "max", required = false) Integer max) {

    log.info("Query for index");
    ZoneId tz = TimeZones.resolve(timezoneCookie);

    LocalDateTime fromDateTime = parseFromDateTime(fromDateTimeStr);
    LocalDateTime tillDateTime = parseTillDateTime(tillDateTimeStr);

    PagerParams pagerParams = new PagerParams(offset == null ? 0 : offset, max == null ? 150 : max);

    setModelAttributes(
        model,
        filterByUser,
        filterByService,
        filterByAction,
        showNonRootSpans,
        onlyExceptions,
        showNoTraceId,
        fromDateTime,
        tillDateTime,
        filterByLogContains);

    model.addAttribute(
        "querySuffix",
        buildQuerySuffix(
            fromDateTimeStr,
            tillDateTimeStr,
            filterByUser,
            filterByService,
            filterByAction,
            showNonRootSpans,
            onlyExceptions,
            showNoTraceId,
            filterByLogContains));

    Query<String, SpanRow> q =
        buildQuery(
            filterByUser,
            filterByService,
            filterByAction,
            showNonRootSpans,
            onlyExceptions,
            showNoTraceId,
            fromDateTime,
            tillDateTime,
            tz);

    log.info("Before query");
    PaginatedList<SpanRow> spans;
    if (!StringUtils.hasText(filterByLogContains) || filterByLogContains.trim().length() < 4) {
      spans = q.find(pagerParams, spanRowService.orderBy(SpanRow::getFinishedAt).desc());
    } else {
      spans = findInContents(q, filterByLogContains);
    }
    SpansResponseDto resultDto = buildSpansResponseDto(spans, tz);
    log.info("After query");

    model.addAttribute("result", resultDto);
    model.addAttribute("pager", buildPager(spans));
    model.addAttribute("offset", offset);
    model.addAttribute("max", max);

    log.info("End of index method");
    return "index";
  }

  private List<Page> buildPager(PaginatedList<SpanRow> spans) {
    List<Page> pages = new LinkedList<>();
    int max = (int) spans.getPagerParams().getMax();
    // NOTE: Do not show too many pages -- this is just cluttering screen space and not really
    // useful
    for (int i = 0; i < spans.getTotalResults() && pages.size() < 50; i += max) {
      Page page = new Page();
      page.setIdx(i / max);
      page.setOffset(i);
      page.setCurrent(spans.getPagerParams().getOffset() == i);
      page.setMax(max);
      pages.add(page);
    }
    return pages;
  }

  private Query<String, SpanRow> buildQuery(
      String filterByUser,
      String filterByService,
      String filterByAction,
      boolean showNonRootSpans,
      boolean onlyExceptions,
      boolean showNoTraceId,
      LocalDateTime fromDateTime,
      LocalDateTime tillDateTime,
      ZoneId tz) {
    Query<String, SpanRow> q = spanRowService.query();

    if (fromDateTime != null) {
      long from =
          fromDateTime.atZone(tz).withZoneSameInstant(ZoneOffset.UTC).toEpochSecond() * 1000;
      q.ge(SpanRow::getFinishedAt, from);
    }

    if (tillDateTime != null) {
      long till =
          tillDateTime.atZone(tz).withZoneSameInstant(ZoneOffset.UTC).toEpochSecond() * 1000;
      q.le(SpanRow::getFinishedAt, till);
    }

    if (!showNonRootSpans) {
      q.eq(SpanRow::getParentSpanId, "");
    }
    if (!showNoTraceId) {
      q.eq(SpanRow::isNoTraceId, false);
    }
    if (StringUtils.hasText(filterByUser)) {
      String trimmedUser = filterByUser.trim();
      if (trimmedUser.equals("*")) {
        q.or(spanRowService.query().isNotNull(SpanRow::getUserId));
      } else {
        q.or(
            spanRowService.query().eq(SpanRow::getUserId, trimmedUser),
            spanRowService.query().eq(SpanRow::getIp, trimmedUser));
      }
    }
    if (StringUtils.hasText(filterByService)) {
      q.eq(SpanRow::getServiceName, filterByService.trim());
    }
    if (StringUtils.hasText(filterByAction)) {
      q.contains(SpanRow::getAction, filterByAction.trim());
    }
    if (onlyExceptions) {
      q.eq(SpanRow::isHasException, true);
    }
    return q;
  }

  private static void setModelAttributes(
      Model model,
      String filterByUser,
      String filterByService,
      String filterByAction,
      boolean showNonRootSpans,
      boolean onlyExceptions,
      boolean showNoTraceId,
      LocalDateTime fromDateTime,
      LocalDateTime tillDateTime,
      String filterByLogContains) {
    model.addAttribute(
        "fromDateTime", fromDateTime == null ? "" : fromDateTime.format(DATE_TIME_FORMAT));
    model.addAttribute(
        "tillDateTime", tillDateTime == null ? "" : tillDateTime.format(DATE_TIME_FORMAT));
    model.addAttribute("filterByUser", filterByUser);
    model.addAttribute("filterByService", filterByService);
    model.addAttribute("filterByAction", filterByAction);
    model.addAttribute("showNonRootSpans", showNonRootSpans);
    model.addAttribute("onlyExceptions", onlyExceptions);
    model.addAttribute("showNoTraceId", showNoTraceId);
    model.addAttribute("filterByLogContains", filterByLogContains);
  }

  private static LocalDateTime parseTillDateTime(String tillDateTimeStr) {
    if (StringUtils.hasText(tillDateTimeStr)) {
      return LocalDateTime.parse(tillDateTimeStr, DATE_TIME_FORMAT);
    }
    return null;
  }

  private static LocalDateTime parseFromDateTime(String fromDateTimeStr) {
    if (StringUtils.hasText(fromDateTimeStr)) {
      return LocalDateTime.parse(fromDateTimeStr, DATE_TIME_FORMAT);
    }
    return null;
  }

  private SpansResponseDto buildSpansResponseDto(PaginatedList<SpanRow> spans, ZoneId tz) {
    SpansResponseDto ret = new SpansResponseDto();
    ret.setTimezone(tz);
    ret.setTotalResults(spans.getTotalResults());
    ret.setPagerParams(spans.getPagerParams());
    ret.setItems(spans.getItems().stream().map(x -> toSpanDto(x, tz)).collect(Collectors.toList()));
    return ret;
  }

  private static SpanDto toSpanDto(SpanRow spanRow, ZoneId tz) {
    SpanDto ret = new SpanDto();
    ret.setRow(spanRow);
    ret.setTimestamp(formatTimestamp(spanRow.getFinishedAt(), tz));
    return ret;
  }

  /**
   * HTML-based view of the trace contents. The timezone needed by the page is provided by {@code
   * BaseControllerAdvice}.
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
   * HTML-based view of the span contents. Resolves the trace this span belongs to; when there is no
   * SpanRow for the given id, falls back to spans referring to it as parent - mirroring the
   * resolution logic of {@link #getSpanRaw(String, HttpServletResponse, boolean, String)}.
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
    // root spans store an empty string as parentSpanId; take the earliest one like the index does
    return spanRowService
        .query()
        .eq(SpanRow::getTraceId, traceId)
        .eq(SpanRow::getParentSpanId, "")
        .findAll(orderByStartedAt)
        .stream()
        .map(SpanRow::getAction)
        .filter(StringUtils::hasText)
        .findFirst()
        .orElse(null);
  }

  @GetMapping("/trace/{traceId}/raw")
  public void getTraceRaw(
      @PathVariable("traceId") String traceId,
      HttpServletResponse response,
      @CookieValue(name = TimeZones.COOKIE_NAME, required = false) String timezoneCookie)
      throws Exception {
    Preconditions.checkArgument(StringUtils.hasText(traceId), "Trace ID required");
    ZoneId tz = TimeZones.resolve(timezoneCookie);

    response.setContentType("text/plain; charset=UTF-8");
    response.setCharacterEncoding("UTF-8");
    PrintWriter out = new PrintWriterSkipNulls(response.getWriter());

    // Headers of all spans of this trace, then the log lines
    for (SpanRow spanRow :
        spanRowService.query().eq(SpanRow::getTraceId, traceId).findAll(orderByStartedAt)) {
      outSpanHeader(spanRow, out, tz);
    }

    renderTrace(traceId, out, tz);
  }

  private void renderTrace(String traceId, PrintWriter out, ZoneId tz) {
    logLinesIoService.pump(
        traceId,
        event -> {
          outLine(event, out, tz);
          return true;
        });
  }

  @GetMapping("/span/{spanId}/raw")
  public void getSpanRaw(
      @PathVariable("spanId") String spanId,
      HttpServletResponse response,
      @RequestParam(name = "recursive", defaultValue = "false") boolean recursive,
      @CookieValue(name = TimeZones.COOKIE_NAME, required = false) String timezoneCookie)
      throws Exception {
    Preconditions.checkArgument(StringUtils.hasText(spanId), "Span ID required");
    ZoneId tz = TimeZones.resolve(timezoneCookie);

    response.setContentType("text/plain; charset=UTF-8");
    response.setCharacterEncoding("UTF-8");
    PrintWriter out = new PrintWriterSkipNulls(response.getWriter());

    // Find this span and all child spans
    List<SpanRow> spans = findThisAndChildSpans(spanId);
    Set<String> spanIds = spans.stream().map(SpanRow::getId).collect(Collectors.toSet());
    String traceId = spans.stream().map(SpanRow::getTraceId).findFirst().orElse(null);
    if (traceId == null) {
      out.printf("Couldn't identify Trace ID for Span ID %s", spanId);
      return;
    }

    // Traversal above is depth-first, so sort flat to get headers in chronological order
    spans.sort(Comparator.comparingLong(SpanRow::getStartedAt));

    // Headers of the spans actually being displayed: this span only, or this and all child spans
    for (SpanRow spanRow : spans) {
      if (!recursive && !spanId.equals(spanRow.getId())) {
        continue;
      }
      outSpanHeader(spanRow, out, tz);
    }

    logLinesIoService.pump(
        traceId,
        event -> {
          if (recursive) {
            if (!spanIds.contains(event.getSpanId())) {
              return true;
            }
          } else {
            if (!spanId.equals(event.getSpanId())) {
              return true;
            }
          }

          outLine(event, out, tz);
          return true;
        });
  }

  /** Prints a header describing the given SpanRow before its log lines. */
  private void outSpanHeader(SpanRow spanRow, PrintWriter out, ZoneId tz) {
    if (Objects.equals(spanRow.getId(), spanRow.getTraceId())) {
      out.println("Trace ID: " + spanRow.getTraceId());
    } else {
      if (StringUtils.hasText(spanRow.getParentSpanId())
          && Objects.equals(spanRow.getTraceId(), spanRow.getParentSpanId())) {
        // Child the 1st level child
        out.println("Child Span ID: " + spanRow.getId());
      } else {
        out.println("Span ID: " + spanRow.getId() + ", Child of: " + spanRow.getParentSpanId());
      }
    }

    out.println("  action:          " + spanRow.getAction());
    out.println(
        "  user ID:         "
            + (spanRow.getUserId() == null ? "<not specified>" : spanRow.getUserId()));
    out.println("  user IP:         " + spanRow.getIp());
    out.println("  Started At:      " + formatTimestamp(spanRow.getStartedAt(), tz));
    out.println(
        "  Finished At:     "
            + formatTimestamp(spanRow.getFinishedAt(), tz)
            + " ("
            + formatDuration(spanRow.getFinishedAt() - spanRow.getStartedAt())
            + ")");

    out.println("  node IP / Name:  " + spanRow.getNodeIp() + " / " + spanRow.getNodeName());
    out.println("  Service:         " + spanRow.getServiceName());
    out.println("  Service version: " + spanRow.getServiceVersion());

    out.println();
  }

  private static String formatTimestamp(long timestamp, ZoneId tz) {
    return DATE_TIME_W_SECONDS_FORMAT.format(
        Instant.ofEpochMilli(timestamp).atZone(tz).toLocalDateTime());
  }

  /** Formats the given duration in a human readable form, e.g. "1h 2m 3s 456ms". */
  private static String formatDuration(long durationMillis) {
    long millis = durationMillis % 1000;
    long seconds = durationMillis / 1000 % 60;
    long minutes = durationMillis / 60_000 % 60;
    long hours = durationMillis / 3_600_000;
    StringBuilder ret = new StringBuilder();
    if (hours > 0) {
      ret.append(hours).append("h ");
    }
    if (minutes > 0) {
      ret.append(minutes).append("m ");
    }
    if (seconds > 0) {
      ret.append(seconds).append("s ");
    }
    if (millis > 0) {
      ret.append(millis).append("ms");
    }
    if (ret.isEmpty()) {
      return "0ms";
    }
    return ret.toString().trim();
  }

  private List<SpanRow> findThisAndChildSpans(String spanId) {
    SpanRow spanRow = spanRowService.findById(spanId);
    if (spanRow != null) {
      return collectThisAndChildSpans(spanRow);
    }

    return resolveChildrenUsingParentIdOnly(spanId);
  }

  /**
   * This is for case when there is no SpanRow for Parent Span ID, but we have spans that refer to
   * this span as parent
   */
  private List<SpanRow> resolveChildrenUsingParentIdOnly(String spanId) {
    List<SpanRow> directChildren =
        spanRowService.query().eq(SpanRow::getParentSpanId, spanId).findAll(orderByStartedAt);
    if (directChildren.isEmpty()) {
      return Collections.emptyList();
    }

    String traceId =
        directChildren.stream()
            .map(SpanRow::getTraceId)
            .findFirst()
            .orElseThrow(
                () -> new IllegalStateException("traceId must not be null in found spans"));

    List<SpanRow> all =
        spanRowService
            .query()
            .eq(SpanRow::getTraceId, traceId)
            .notIn(SpanRow::getId, EasyCrudDtoUtils.enumerateIds(directChildren))
            .findAll(orderByStartedAt);
    if (all.isEmpty()) {
      return directChildren;
    }

    List<SpanRow> ret = new ArrayList<>(directChildren);
    Stack<SpanRow> stack = new Stack<>();
    directChildren.forEach(stack::push);
    resolveChildren(stack, all, ret);

    return ret;
  }

  private List<SpanRow> collectThisAndChildSpans(SpanRow spanRow) {
    List<SpanRow> ret = new ArrayList<>();
    ret.add(spanRow);

    List<SpanRow> all =
        spanRowService
            .query()
            .eq(SpanRow::getTraceId, spanRow.getTraceId())
            .ne(SpanRow::getId, spanRow.getId())
            .findAll(orderByStartedAt);

    if (all.isEmpty()) {
      return ret;
    }

    Stack<SpanRow> stack = new Stack<>();
    stack.push(spanRow);
    resolveChildren(stack, all, ret);

    return ret;
  }

  private static void resolveChildren(Stack<SpanRow> stack, List<SpanRow> all, List<SpanRow> ret) {
    while (!stack.isEmpty()) {
      SpanRow cur = stack.pop();
      List<SpanRow> children =
          all.stream()
              .filter(x -> cur.getId().equals(x.getParentSpanId()))
              .collect(Collectors.toList());
      children.forEach(stack::push);
      ret.addAll(children);
    }
  }

  private void outLine(LogEventData event, PrintWriter os, ZoneId tz) {
    try {
      os.print(
          DATE_TIME_W_SECONDS_FORMAT.format(
              Instant.ofEpochMilli(event.getTimeStamp()).atZone(tz).toLocalDateTime()));
      os.print("  ");
      padRight(5, event.getSeverity(), os);
      os.print("  ");
      os.print(event.getSpanId());
      os.print("  ");
      os.print(event.getServiceName());
      os.print("  ");
      os.print(getShortLoggerName(event));
      os.print("  ");
      os.print(event.getMessage());
      os.println();

      if (event.getExceptionsChain() != null) {
        for (ExceptionDescription exception : event.getExceptionsChain()) {
          os.print(exception.getExceptionClass());
          os.print(": ");
          os.println(exception.getMessage());
          for (StackTraceRow stRow : exception.getStackTrace()) {
            os.print("    ");
            os.print(stRow.toString());
            os.println();
          }
        }
        os.println();
      }

    } catch (Exception e) {
      log.warn("Failed to out log line", e);
    }
  }

  private void padRight(int count, String severity, PrintWriter os) {
    if (severity == null) {
      printSpaces(count, os);
      return;
    }

    if (severity.length() >= count) {
      os.print(severity);
      return;
    }

    printSpaces(count - severity.length(), os);
    os.print(severity);
  }

  private static void printSpaces(int count, PrintWriter os) {
    for (int i = 0; i < count; i++) {
      os.print(" ");
    }
  }

  private static String getShortLoggerName(LogEventData event) {
    String ret = event.getLoggerName();
    if (!ret.contains(".")) {
      return ret;
    }
    int dotPos = ret.lastIndexOf('.');
    return ret.substring(dotPos + 1);
  }

  private PaginatedList<SpanRow> findInContents(
      Query<String, SpanRow> q, String filterByLogContains) {
    List<SpanRow> spans = q.findAll(spanRowService.orderBy(SpanRow::getFinishedAt).desc());
    String lowerCase = filterByLogContains.toLowerCase();
    List<SpanRow> list =
        spans.stream().filter(spanRow -> traceContains(spanRow.getTraceId(), lowerCase)).toList();
    return new PaginatedList<>(PagerParams.ALL, list, list.size());
  }

  private boolean traceContains(String traceId, String needleLower) {
    AtomicBoolean found = new AtomicBoolean(false);
    try {
      logLinesIoService.pump(
          traceId,
          event -> {
            try {
              // Message
              String msg = event.getMessage();
              if (msg != null && msg.toLowerCase().contains(needleLower)) {
                found.set(true);
                return false;
              }
              // Exceptions
              if (event.getExceptionsChain() != null) {
                for (ExceptionDescription ex : event.getExceptionsChain()) {
                  String exClass = ex.getExceptionClass();
                  if (exClass != null && exClass.toLowerCase().contains(needleLower)) {
                    found.set(true);
                    return false;
                  }
                  String exMsg = ex.getMessage();
                  if (exMsg != null && exMsg.toLowerCase().contains(needleLower)) {
                    found.set(true);
                    return false;
                  }
                  StackTraceRow[] stack = ex.getStackTrace();
                  if (stack != null) {
                    for (StackTraceRow row : stack) {
                      String rowStr = row == null ? null : row.toString();
                      if (rowStr != null && rowStr.toLowerCase().contains(needleLower)) {
                        found.set(true);
                        return false;
                      }
                    }
                  }
                }
              }
            } catch (Exception e) {
              log.warn("Error during log content scan", e);
            }
            return true;
          });
    } catch (Exception e) {
      log.warn("Failed to pump logs for trace {}", traceId, e);
    }
    return found.get();
  }

  private static String buildQuerySuffix(
      String fromDateTimeStr,
      String tillDateTimeStr,
      String filterByUser,
      String filterByService,
      String filterByAction,
      boolean showNonRootSpans,
      boolean onlyExceptions,
      boolean showNoTraceId,
      String filterByLogContains) {
    StringBuilder sb = new StringBuilder();
    if (StringUtils.hasText(fromDateTimeStr)) {
      sb.append("&from-datetime=")
          .append(URLEncoder.encode(fromDateTimeStr, StandardCharsets.UTF_8));
    }
    if (StringUtils.hasText(tillDateTimeStr)) {
      sb.append("&till-datetime=")
          .append(URLEncoder.encode(tillDateTimeStr, StandardCharsets.UTF_8));
    }
    if (StringUtils.hasText(filterByUser)) {
      sb.append("&user=").append(URLEncoder.encode(filterByUser, StandardCharsets.UTF_8));
    }
    if (StringUtils.hasText(filterByService)) {
      sb.append("&service=").append(URLEncoder.encode(filterByService, StandardCharsets.UTF_8));
    }
    if (StringUtils.hasText(filterByAction)) {
      sb.append("&action=").append(URLEncoder.encode(filterByAction, StandardCharsets.UTF_8));
    }
    if (showNonRootSpans) {
      sb.append("&show-non-root-spans=true");
    }
    if (onlyExceptions) {
      sb.append("&only-exceptions=true");
    }
    if (showNoTraceId) {
      sb.append("&show-no-trace-id=true");
    }
    if (StringUtils.hasText(filterByLogContains)) {
      sb.append("&log-contains=")
          .append(URLEncoder.encode(filterByLogContains, StandardCharsets.UTF_8));
    }
    return sb.toString();
  }
}
