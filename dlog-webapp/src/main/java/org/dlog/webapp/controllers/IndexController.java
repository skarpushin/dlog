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
import org.dlog.webapp.utils.HumanReadableDuration;
import org.dlog.webapp.utils.IndexPreferences;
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
import org.summerb.utils.easycrud.api.dto.Top;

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

  /** Keyset paging order: newest first, ties broken by id so the total order is deterministic */
  private final OrderBy orderByFinishedAt;

  private final OrderBy orderById;

  public IndexController(SpanRowService spanRowService, LogLinesIoService logLinesIoService) {
    this.spanRowService = spanRowService;
    this.logLinesIoService = logLinesIoService;

    orderByStartedAt = spanRowService.orderBy(SpanRow::getStartedAt).asc();
    orderByFinishedAt = spanRowService.orderBy(SpanRow::getFinishedAt).desc();
    orderById = spanRowService.orderBy(SpanRow::getId).desc();
  }

  @GetMapping("/")
  public String index(
      Model model,
      @CookieValue(name = TimeZones.COOKIE_NAME, required = false) String timezoneCookie,
      @CookieValue(name = IndexPreferences.PAGE_SIZE_COOKIE_NAME, required = false)
          String pageSizeCookie,
      @CookieValue(name = IndexPreferences.SCAN_LIMIT_COOKIE_NAME, required = false)
          String scanLimitCookie,
      @RequestParam(name = "from-datetime", required = false) String fromDateTimeStr,
      @RequestParam(name = "till-datetime", required = false) String tillDateTimeStr,
      @RequestParam(name = "user", required = false) String filterByUser,
      @RequestParam(name = "service", required = false) String filterByService,
      @RequestParam(name = "tenant", required = false) String filterByTenantId,
      @RequestParam(name = "action", required = false) String filterByAction,
      @RequestParam(name = "show-non-root-spans", required = false) boolean showNonRootSpans,
      @RequestParam(name = "only-exceptions", required = false) boolean onlyExceptions,
      @RequestParam(name = "show-no-trace-id", required = false) boolean showNoTraceId,
      @RequestParam(name = "log-contains", required = false) String filterByLogContains,
      @RequestParam(name = "older-than", required = false) Long olderThan,
      @RequestParam(name = "older-span", required = false) String olderSpan) {

    log.info("Query for index");
    ZoneId tz = TimeZones.resolve(timezoneCookie);
    int pageSize = IndexPreferences.resolvePageSize(pageSizeCookie);
    int scanLimit = IndexPreferences.resolveScanLimit(scanLimitCookie);

    LocalDateTime fromDateTime = parseFromDateTime(fromDateTimeStr);
    LocalDateTime tillDateTime = parseTillDateTime(tillDateTimeStr);

    setModelAttributes(
        model,
        filterByUser,
        filterByService,
        filterByTenantId,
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
            filterByTenantId,
            filterByAction,
            showNonRootSpans,
            onlyExceptions,
            showNoTraceId,
            filterByLogContains));

    model.addAttribute("pageSize", pageSize);
    model.addAttribute("pageSizeOptions", IndexPreferences.PAGE_SIZE_OPTIONS);
    model.addAttribute("scanLimit", scanLimit);
    model.addAttribute("scanLimitOptions", IndexPreferences.SCAN_LIMIT_OPTIONS);

    Query<String, SpanRow> q =
        buildQuery(
            filterByUser,
            filterByService,
            filterByTenantId,
            filterByAction,
            showNonRootSpans,
            onlyExceptions,
            showNoTraceId,
            fromDateTime,
            tillDateTime,
            tz);
    applyKeysetCursor(q, olderThan, olderSpan);

    log.info("Before query");
    List<SpanRow> spans;
    boolean hasMore;
    boolean logScanTruncated = false;
    LogScanOutcome logScanOutcome = null;
    if (!StringUtils.hasText(filterByLogContains) || filterByLogContains.trim().length() < 4) {
      // Count-free keyset page: pageSize rows newest-first, continuing strictly behind the cursor
      // of the previously displayed page. A full page means older traces may exist
      spans = q.findPage(new Top(pageSize), orderByFinishedAt, orderById);
      hasMore = spans.size() == pageSize;
    } else {
      // The log-contents filter scans the log files of every candidate span -- expensive, so the
      // scan stops as soon as a full page of matches is collected or at the boundary of the
      // user-selected window, whichever comes first. The covered time span is reported and the
      // next page continues strictly behind the oldest scanned candidate (even a non-matching
      // one), so older traces stay reachable page by page
      List<SpanRow> candidates = q.findPage(new Top(scanLimit), orderByFinishedAt, orderById);
      String lowerCase = filterByLogContains.toLowerCase();
      List<SpanRow> matched = new ArrayList<>();
      int scanned = 0;
      while (scanned < candidates.size() && matched.size() < pageSize) {
        SpanRow candidate = candidates.get(scanned++);
        if (traceContains(candidate, lowerCase)) {
          matched.add(candidate);
        }
      }
      spans = List.copyOf(matched);
      boolean pageFilled = matched.size() == pageSize;
      // Older traces remain either unscanned behind the page boundary or outside the window
      hasMore = candidates.size() == scanLimit || (pageFilled && scanned < candidates.size());
      logScanTruncated = candidates.size() == scanLimit && !pageFilled;
      if (!candidates.isEmpty()) {
        logScanOutcome =
            new LogScanOutcome(scanned, candidates.get(0), candidates.get(scanned - 1));
      }
    }
    SpansResponseDto resultDto =
        buildSpansResponseDto(spans, tz, pageSize, hasMore, logScanTruncated, logScanOutcome);
    log.info("After query");

    model.addAttribute("result", resultDto);

    log.info("End of index method");
    return "index";
  }

  /**
   * Keyset paging cursor: continue right after the oldest row of the previously displayed page.
   * Rows sharing the boundary millisecond are ordered by id, so the cursor must mirror that
   * tie-break -- a plain "finishedAt older than the boundary" predicate would silently skip tied
   * rows
   */
  private void applyKeysetCursor(Query<String, SpanRow> q, Long olderThan, String olderSpanId) {
    if (olderThan == null) {
      return;
    }
    if (StringUtils.hasText(olderSpanId)) {
      Query<String, SpanRow> tiedOlder = spanRowService.query();
      tiedOlder.eq(SpanRow::getFinishedAt, olderThan);
      tiedOlder.less(SpanRow::getId, olderSpanId);
      q.or(spanRowService.query().less(SpanRow::getFinishedAt, olderThan), tiedOlder);
    } else {
      q.less(SpanRow::getFinishedAt, olderThan);
    }
  }

  private Query<String, SpanRow> buildQuery(
      String filterByUser,
      String filterByService,
      String filterByTenantId,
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
      q.isNull(SpanRow::getParentSpanId);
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
    if (StringUtils.hasText(filterByTenantId)) {
      q.eq(SpanRow::getTenantId, filterByTenantId.trim());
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
      String filterByTenantId,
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
    model.addAttribute("filterByTenantId", filterByTenantId);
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

  /**
   * Outcome of the log-contents scan: how many candidate spans were analyzed (their log files read)
   * and the newest/oldest of them, regardless of whether they matched the searched substring
   */
  private record LogScanOutcome(int scannedCount, SpanRow youngestScanned, SpanRow oldestScanned) {}

  /**
   * Assembles the page result: the displayed time span between the newest and the oldest rows and,
   * when a full page was returned, the keyset cursor pointing at the oldest displayed row. When a
   * log-contents scan was performed ({@code logScanOutcome} is not null), the covered time span of
   * that scan is reported and the cursor continues behind the oldest scanned candidate instead
   */
  private SpansResponseDto buildSpansResponseDto(
      List<SpanRow> spans,
      ZoneId tz,
      int pageSize,
      boolean hasMore,
      boolean logScanTruncated,
      LogScanOutcome logScanOutcome) {
    SpansResponseDto ret = new SpansResponseDto();
    ret.setTimezone(tz);
    ret.setPageSize(pageSize);
    ret.setHasMore(hasMore);
    ret.setLogScanTruncated(logScanTruncated);
    ret.setItems(spans.stream().map(x -> toSpanDto(x, tz)).collect(Collectors.toList()));
    if (!spans.isEmpty()) {
      SpanRow newest = spans.get(0);
      SpanRow oldest = spans.get(spans.size() - 1);
      ret.setDisplayedTimeSpan(
          HumanReadableDuration.format(newest.getFinishedAt() - oldest.getFinishedAt()));
    }
    if (hasMore) {
      // The cursor continues strictly behind the last analyzed row: the oldest displayed one for
      // a regular page, the oldest scanned candidate (even a non-matching one) for a log-contents
      // scan
      SpanRow cursorRow =
          logScanOutcome != null ? logScanOutcome.oldestScanned() : spans.get(spans.size() - 1);
      ret.setOlderThanFinishedAt(cursorRow.getFinishedAt());
      ret.setOlderThanSpanId(cursorRow.getId());
    }
    if (logScanOutcome != null) {
      ret.setLogScanScannedCount(logScanOutcome.scannedCount());
      ret.setLogScanYoungestFinishedAt(
          formatTimestamp(logScanOutcome.youngestScanned().getFinishedAt(), tz));
      ret.setLogScanOldestFinishedAt(
          formatTimestamp(logScanOutcome.oldestScanned().getFinishedAt(), tz));
    }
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
    Long bucketMillis = spanRowService.findTraceBucket(traceId);
    if (bucketMillis == null) {
      return;
    }

    logLinesIoService.pump(
        traceId,
        bucketMillis,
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

    Long bucketMillis = spanRowService.findTraceBucket(traceId);
    if (bucketMillis == null) {
      return;
    }

    logLinesIoService.pump(
        traceId,
        bucketMillis,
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
    out.println(
        "  tenant ID:       "
            + (spanRow.getTenantId() == null ? "<not specified>" : spanRow.getTenantId()));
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

  private boolean traceContains(SpanRow spanRow, String needleLower) {
    AtomicBoolean found = new AtomicBoolean(false);
    try {
      logLinesIoService.pump(
          spanRow.getTraceId(),
          spanRow.getBucket(),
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
      log.warn("Failed to pump logs for trace {}", spanRow.getTraceId(), e);
    }
    return found.get();
  }

  private static String buildQuerySuffix(
      String fromDateTimeStr,
      String tillDateTimeStr,
      String filterByUser,
      String filterByService,
      String filterByTenantId,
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
    if (StringUtils.hasText(filterByTenantId)) {
      sb.append("&tenant=").append(URLEncoder.encode(filterByTenantId, StandardCharsets.UTF_8));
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
