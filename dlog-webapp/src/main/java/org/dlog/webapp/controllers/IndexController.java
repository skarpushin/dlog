package org.dlog.webapp.controllers;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.security.DLogRoles;
import org.dlog.webapp.utils.HumanReadableDuration;
import org.dlog.webapp.utils.IndexPreferences;
import org.dlog.webapp.utils.TimeZones;
import org.dlog.webapp.utils.TimestampFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.annotation.Secured;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.easycrud.query.Query;
import org.summerb.security.api.Roles;
import org.summerb.utils.easycrud.api.dto.Top;

/**
 * Serves the index page of the WebUI: the traces of the logs index under the filters of the page,
 * in pages which continue behind the oldest trace shown. The trace and the span pages are served by
 * {@link TraceController}.
 */
@Controller
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG})
public class IndexController {
  private final Logger log = LoggerFactory.getLogger(getClass());

  /** Holds the minute-precision pattern of the date-time filters of the index page. */
  private static final DateTimeFormatter DATE_TIME_FORMAT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

  private final SpanRowService spanRowService;
  private final LogLinesIoService logLinesIoService;
  private final OrderBy orderByStartedAt;

  /**
   * Holds the keyset paging order which serves the paging contract of {@link SpansListDto}, newest
   * first with ties broken by id.
   */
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

    Query<String, SpanRow> query =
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
    applyKeysetCursor(query, olderThan, olderSpan);
    SpansPage page = findSpansPage(query, filterByLogContains, pageSize, scanLimit);

    model.addAttribute("result", buildSpansListDto(page, tz, pageSize));

    log.info("End of index method");
    return "index";
  }

  /**
   * Finds the page behind the keyset cursor. A log-contents filter needs the log files of the
   * candidates to be read; without it the newest rows are the page.
   */
  private SpansPage findSpansPage(
      Query<String, SpanRow> query, String filterByLogContains, int pageSize, int scanLimit) {
    log.info("Before query");
    SpansPage ret;
    if (logFilterIsTooShort(filterByLogContains)) {
      ret = newestSpansPage(query, pageSize);
    } else {
      ret = spansMatchingLogContents(query, filterByLogContains, pageSize, scanLimit);
    }
    log.info("After query");
    return ret;
  }

  private static boolean logFilterIsTooShort(String filterByLogContains) {
    return !StringUtils.hasText(filterByLogContains) || filterByLogContains.trim().length() < 4;
  }

  private SpansPage newestSpansPage(Query<String, SpanRow> query, int pageSize) {
    // Count-free keyset page: pageSize rows newest-first, continuing strictly behind the cursor
    // of the previously displayed page. A full page means older traces may exist
    List<SpanRow> spans = query.findPage(new Top(pageSize), orderByFinishedAt, orderById);
    return new SpansPage(spans, spans.size() == pageSize, false, null);
  }

  private SpansPage spansMatchingLogContents(
      Query<String, SpanRow> query, String filterByLogContains, int pageSize, int scanLimit) {
    // The log-contents filter scans the log files of every candidate span -- expensive, so the
    // scan stops as soon as a full page of matches is collected or at the boundary of the
    // user-selected window, whichever comes first. The covered time span is reported and the
    // next page continues strictly behind the oldest scanned candidate (even a non-matching
    // one), so older traces stay reachable page by page
    List<SpanRow> candidates = query.findPage(new Top(scanLimit), orderByFinishedAt, orderById);
    String lowerCase = filterByLogContains.toLowerCase();
    List<SpanRow> matched = new ArrayList<>();
    int scanned = 0;
    while (scanned < candidates.size() && matched.size() < pageSize) {
      SpanRow candidate = candidates.get(scanned++);
      if (traceContains(candidate, lowerCase)) {
        matched.add(candidate);
      }
    }

    boolean pageFilled = matched.size() == pageSize;
    // Older traces remain either unscanned behind the page boundary or outside the window
    boolean hasMore = candidates.size() == scanLimit || (pageFilled && scanned < candidates.size());
    LogScanOutcome logScanOutcome =
        candidates.isEmpty()
            ? null
            : new LogScanOutcome(scanned, candidates.get(0), candidates.get(scanned - 1));
    return new SpansPage(
        List.copyOf(matched),
        hasMore,
        candidates.size() == scanLimit && !pageFilled,
        logScanOutcome);
  }

  /**
   * Appends the keyset paging cursor which continues right after the oldest row of the previously
   * displayed page. The cursor mirrors the id tie-break of the paging order described in {@link
   * SpansListDto}.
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
   * One page of the index: the spans to show, newest first, and what the query learned about the
   * pages behind them. {@code hasMore} tells whether older traces may exist behind the page. The
   * other two components describe the scan of the log contents which selected the page: {@code
   * logScanTruncated} tells whether it stopped at the scan limit before the page was full, and
   * {@code logScanOutcome} is {@code null} when no candidate was scanned.
   */
  private record SpansPage(
      List<SpanRow> spans,
      boolean hasMore,
      boolean logScanTruncated,
      LogScanOutcome logScanOutcome) {}

  /**
   * Assembles the page result for the template. It contains the displayed time span between the
   * newest and the oldest rows and, when a full page was returned, the keyset cursor pointing at
   * the oldest displayed row. When the log contents were scanned, the covered time span of that
   * scan is reported and the cursor continues behind the oldest scanned candidate instead.
   */
  private static SpansListDto buildSpansListDto(SpansPage page, ZoneId tz, int pageSize) {
    SpansListDto ret = new SpansListDto();
    List<SpanRow> spans = page.spans();
    ret.setTimezone(tz);
    ret.setPageSize(pageSize);
    ret.setHasMore(page.hasMore());
    ret.setLogScanTruncated(page.logScanTruncated());
    ret.setItems(spans);
    if (!spans.isEmpty()) {
      SpanRow newest = spans.get(0);
      SpanRow oldest = spans.get(spans.size() - 1);
      ret.setDisplayedTimeSpan(
          HumanReadableDuration.format(newest.getFinishedAt() - oldest.getFinishedAt()));
    }
    LogScanOutcome logScanOutcome = page.logScanOutcome();
    if (page.hasMore()) {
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
          TimestampFormat.format(logScanOutcome.youngestScanned().getFinishedAt(), tz));
      ret.setLogScanOldestFinishedAt(
          TimestampFormat.format(logScanOutcome.oldestScanned().getFinishedAt(), tz));
    }
    return ret;
  }

  private boolean traceContains(SpanRow spanRow, String needleLower) {
    AtomicBoolean found = new AtomicBoolean(false);
    try {
      logLinesIoService.pump(
          spanRow.getTraceId(), spanRow.getBucket(), event -> scanEvent(event, needleLower, found));
    } catch (Exception e) {
      log.warn("Failed to pump logs for trace {}", spanRow.getTraceId(), e);
    }
    return found.get();
  }

  /**
   * Scans one event of the trace for the text and remembers the first match. Returns {@code false}
   * to stop the scan once the text is found; an event that cannot be scanned is skipped.
   */
  private boolean scanEvent(LogEventData event, String needleLower, AtomicBoolean found) {
    try {
      if (eventContains(event, needleLower)) {
        found.set(true);
        return false;
      }
    } catch (Exception e) {
      log.warn("Error during log content scan", e);
    }
    return true;
  }

  /**
   * Returns {@code true} when the message of the event, or the class, the message or a stack trace
   * row of one of its exceptions, contains the text.
   */
  private static boolean eventContains(LogEventData event, String needleLower) {
    String msg = event.getMessage();
    if (msg != null && msg.toLowerCase().contains(needleLower)) {
      return true;
    }
    ExceptionDescription[] exceptionsChain = event.getExceptionsChain();
    if (exceptionsChain == null) {
      return false;
    }
    for (ExceptionDescription exception : exceptionsChain) {
      if (exceptionContains(exception, needleLower)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns {@code true} when the class, the message or a stack trace row of the exception contains
   * the text.
   */
  private static boolean exceptionContains(ExceptionDescription exception, String needleLower) {
    String exClass = exception.getExceptionClass();
    if (exClass != null && exClass.toLowerCase().contains(needleLower)) {
      return true;
    }
    String exMsg = exception.getMessage();
    if (exMsg != null && exMsg.toLowerCase().contains(needleLower)) {
      return true;
    }
    StackTraceRow[] stack = exception.getStackTrace();
    if (stack == null) {
      return false;
    }
    for (StackTraceRow row : stack) {
      String rowStr = row == null ? null : row.toString();
      if (rowStr != null && rowStr.toLowerCase().contains(needleLower)) {
        return true;
      }
    }
    return false;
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
