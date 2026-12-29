package org.dlog.webapp.traces_index.impl;

import com.google.common.base.Preconditions;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.FileShard;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.traces_index.IndexFilters;
import org.dlog.webapp.traces_index.LogSearchProgress;
import org.dlog.webapp.traces_index.SpansListDto;
import org.dlog.webapp.traces_index.TracesIndexService;
import org.dlog.webapp.utils.HumanReadableDuration;
import org.dlog.webapp.utils.TimestampFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.easycrud.query.Query;
import org.summerb.utils.easycrud.api.dto.Top;

/**
 * Reads the traces index database for the pages of the traces index and, when the log contents are
 * searched, the stored log lines of the candidate traces.
 */
public class TracesIndexServiceImpl implements TracesIndexService {
  private final Logger log = LoggerFactory.getLogger(getClass());

  /** Deserializes the stored lines of the candidates of a log-contents search. */
  private static final Gson gson = new GsonBuilder().create();

  /** Holds the minute-precision pattern of the date-time filters of the traces index page. */
  private static final DateTimeFormatter DATE_TIME_FORMAT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

  /**
   * Holds the keyset paging order which serves the paging contract of {@link SpansListDto}, newest
   * first with ties broken by id.
   */
  private final OrderBy orderByFinishedAt;

  private final OrderBy orderById;

  private final SpanRowService spanRowService;
  private final LogLinesIoService logLinesIoService;

  public TracesIndexServiceImpl(
      SpanRowService spanRowService, LogLinesIoService logLinesIoService) {
    Preconditions.checkNotNull(spanRowService, "spanRowService must not be null");
    Preconditions.checkNotNull(logLinesIoService, "logLinesIoService must not be null");
    this.spanRowService = spanRowService;
    this.logLinesIoService = logLinesIoService;
    orderByFinishedAt = spanRowService.orderBy(SpanRow::getFinishedAt).desc();
    orderById = spanRowService.orderBy(SpanRow::getId).desc();
  }

  @Override
  public boolean searchesLogContents(IndexFilters filters) {
    Preconditions.checkNotNull(filters, "filters must not be null");
    String filterByLogContains = filters.getFilterByLogContains();
    return StringUtils.hasText(filterByLogContains) && filterByLogContains.trim().length() >= 4;
  }

  @Override
  public SpansListDto findNewestSpans(IndexFilters filters, int pageSize) {
    Preconditions.checkNotNull(filters, "filters must not be null");
    Preconditions.checkArgument(pageSize >= 1, "pageSize must be >= 1: " + pageSize);
    Query<String, SpanRow> query = buildQuery(filters);
    // Count-free keyset page: pageSize rows newest-first, continuing strictly behind the cursor
    // of the previously displayed page. A full page means older traces may exist
    List<SpanRow> spans = query.findPage(new Top(pageSize), orderByFinishedAt, orderById);
    SpansPage page = new SpansPage(spans, spans.size() == pageSize, false, null, false);
    return toSpansListDto(page, filters.getTimezone(), pageSize);
  }

  @Override
  public SpansListDto searchLogContents(
      IndexFilters filters, int pageSize, int scanLimit, LogSearchProgress searchProgress) {
    Preconditions.checkNotNull(filters, "filters must not be null");
    Preconditions.checkArgument(pageSize >= 1, "pageSize must be >= 1: " + pageSize);
    Preconditions.checkArgument(scanLimit >= 1, "scanLimit must be >= 1: " + scanLimit);
    Preconditions.checkNotNull(searchProgress, "searchProgress must not be null");
    // The log-contents filter scans the stored log lines of the candidate traces -- expensive, so
    // the scan stops as soon as a full page of matches is collected, at the boundary of the
    // user-selected window or when nobody watches the search anymore, whichever comes first. The
    // covered time span is reported and the next page continues strictly behind the oldest
    // scanned candidate (even a non-matching one), so older traces stay reachable page by page
    searchProgress.searchStarted(scanLimit);
    Query<String, SpanRow> query = buildQuery(filters);
    List<SpanRow> candidates = query.findPage(new Top(scanLimit), orderByFinishedAt, orderById);
    LogContentsScan scan =
        new LogContentsScan(filters.getFilterByLogContains(), pageSize, searchProgress);
    scan.analyzeCandidates(candidates);
    return toSpansListDto(
        buildScannedPage(candidates, scan, pageSize, scanLimit), filters.getTimezone(), pageSize);
  }

  @Override
  public String buildQuerySuffix(IndexFilters filters) {
    Preconditions.checkNotNull(filters, "filters must not be null");
    StringBuilder sb = new StringBuilder();
    appendParameter(sb, "from-datetime", filters.getFromDateTime());
    appendParameter(sb, "till-datetime", filters.getTillDateTime());
    appendParameter(sb, "user", filters.getFilterByUser());
    appendParameter(sb, "service", filters.getFilterByService());
    appendParameter(sb, "tenant", filters.getFilterByTenantId());
    appendParameter(sb, "action", filters.getFilterByAction());
    if (filters.isShowNonRootSpans()) {
      sb.append("&show-non-root-spans=true");
    }
    if (filters.isOnlyExceptions()) {
      sb.append("&only-exceptions=true");
    }
    if (filters.isShowNoTraceId()) {
      sb.append("&show-no-trace-id=true");
    }
    appendParameter(sb, "log-contains", filters.getFilterByLogContains());
    return sb.toString();
  }

  private static void appendParameter(StringBuilder sb, String name, String value) {
    if (StringUtils.hasText(value)) {
      sb.append('&')
          .append(name)
          .append('=')
          .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
    }
  }

  /**
   * Builds the query of the spans under the filters of the page, continuing behind the keyset
   * cursor of the filters.
   */
  private Query<String, SpanRow> buildQuery(IndexFilters filters) {
    Query<String, SpanRow> q = spanRowService.query();
    ZoneId tz = filters.getTimezone();

    LocalDateTime fromDateTime = parseDateTime(filters.getFromDateTime());
    if (fromDateTime != null) {
      long from =
          fromDateTime.atZone(tz).withZoneSameInstant(ZoneOffset.UTC).toEpochSecond() * 1000;
      q.ge(SpanRow::getFinishedAt, from);
    }

    LocalDateTime tillDateTime = parseDateTime(filters.getTillDateTime());
    if (tillDateTime != null) {
      long till =
          tillDateTime.atZone(tz).withZoneSameInstant(ZoneOffset.UTC).toEpochSecond() * 1000;
      q.le(SpanRow::getFinishedAt, till);
    }

    if (!filters.isShowNonRootSpans()) {
      q.isNull(SpanRow::getParentSpanId);
    }
    if (!filters.isShowNoTraceId()) {
      q.eq(SpanRow::isNoTraceId, false);
    }
    if (StringUtils.hasText(filters.getFilterByUser())) {
      String trimmedUser = filters.getFilterByUser().trim();
      if (trimmedUser.equals("*")) {
        q.or(spanRowService.query().isNotNull(SpanRow::getUserId));
      } else {
        q.or(
            spanRowService.query().eq(SpanRow::getUserId, trimmedUser),
            spanRowService.query().eq(SpanRow::getIp, trimmedUser));
      }
    }
    if (StringUtils.hasText(filters.getFilterByService())) {
      q.eq(SpanRow::getServiceName, filters.getFilterByService().trim());
    }
    if (StringUtils.hasText(filters.getFilterByTenantId())) {
      q.eq(SpanRow::getTenantId, filters.getFilterByTenantId().trim());
    }
    if (StringUtils.hasText(filters.getFilterByAction())) {
      q.contains(SpanRow::getAction, filters.getFilterByAction().trim());
    }
    if (filters.isOnlyExceptions()) {
      q.eq(SpanRow::isHasException, true);
    }
    applyKeysetCursor(q, filters.getOlderThan(), filters.getOlderSpan());
    return q;
  }

  /** Parses a date-time filter; a blank value is no bound. */
  private static LocalDateTime parseDateTime(String dateTime) {
    if (!StringUtils.hasText(dateTime)) {
      return null;
    }
    return LocalDateTime.parse(dateTime, DATE_TIME_FORMAT);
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

  /**
   * Assembles the page of the matches of the scan. Older traces remain either unscanned behind the
   * page boundary, behind the scan window, or unscanned because the scan was stopped.
   */
  private static SpansPage buildScannedPage(
      List<SpanRow> candidates, LogContentsScan scan, int pageSize, int scanLimit) {
    boolean pageFilled = scan.isPageFull(pageSize);
    boolean hasMore = candidates.size() == scanLimit || scan.scannedCount() < candidates.size();
    LogScanOutcome logScanOutcome =
        scan.scannedCount() == 0
            ? null
            : new LogScanOutcome(
                scan.scannedCount(), candidates.get(0), candidates.get(scan.scannedCount() - 1));
    return new SpansPage(
        scan.matchedSpans(),
        hasMore,
        candidates.size() == scanLimit && !pageFilled,
        logScanOutcome,
        scan.isStopped());
  }

  /**
   * Assembles the page content for the template. It contains the displayed time span between the
   * newest and the oldest rows and, when a full page was returned, the keyset cursor pointing at
   * the oldest displayed row. When the log contents were scanned, the covered time span of that
   * scan is reported and the cursor continues behind the oldest scanned candidate instead.
   */
  private static SpansListDto toSpansListDto(SpansPage page, ZoneId tz, int pageSize) {
    SpansListDto ret = new SpansListDto();
    List<SpanRow> spans = page.spans();
    ret.setTimezone(tz);
    ret.setPageSize(pageSize);
    ret.setHasMore(page.hasMore());
    ret.setLogScanTruncated(page.logScanTruncated());
    ret.setLogScanStopped(page.logScanStopped());
    ret.setItems(spans);
    if (!spans.isEmpty()) {
      SpanRow newest = spans.get(0);
      SpanRow oldest = spans.get(spans.size() - 1);
      ret.setDisplayedTimeSpan(
          HumanReadableDuration.format(newest.getFinishedAt() - oldest.getFinishedAt()));
    }
    LogScanOutcome logScanOutcome = page.logScanOutcome();
    // A scan which stopped before it analyzed anything has neither a row nor a scanned candidate
    // to continue from
    if (page.hasMore() && (!spans.isEmpty() || logScanOutcome != null)) {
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

  /**
   * One run of the log-contents scan, see {@link #searchLogContents}. It analyzes the candidates
   * newest first and reports its progress. The lines of the candidates live in file shards which
   * hold many traces each, so every file shard is read once as a whole: before a candidate is
   * analyzed, each file shard of its trace which was not read yet is scanned for the text, and the
   * candidate matches when the text was found in the lines of its trace. The scan stops as soon as
   * nobody watches the search anymore.
   */
  private final class LogContentsScan {
    private final LogSearchNeedle needle;
    private final int pageSize;
    private final LogSearchProgress searchProgress;
    private final List<SpanRow> matchedSpans = new ArrayList<>();
    private final Set<FileShard> scannedFileShards = new HashSet<>();
    private final Set<String> matchedTraceIds = new HashSet<>();
    private Set<String> candidateTraceIds = Set.of();
    private Map<String, List<FileShard>> fileShardsByTraceId = Map.of();
    private int scannedCount;
    private boolean stopped;

    private LogContentsScan(
        String filterByLogContains, int pageSize, LogSearchProgress searchProgress) {
      this.needle = new LogSearchNeedle(filterByLogContains);
      this.pageSize = pageSize;
      this.searchProgress = searchProgress;
    }

    /**
     * Analyzes the candidates one by one, newest first, until the page is full, the candidates are
     * exhausted or nobody watches the search anymore.
     */
    private void analyzeCandidates(List<SpanRow> candidates) {
      candidateTraceIds = candidates.stream().map(SpanRow::getTraceId).collect(Collectors.toSet());
      fileShardsByTraceId = logLinesIoService.findFileShardsOfTraces(candidateTraceIds);
      while (scannedCount < candidates.size() && matchedSpans.size() < pageSize) {
        if (!searchProgress.isWatched()) {
          stopped = true;
          return;
        }
        SpanRow candidate = candidates.get(scannedCount++);
        if (traceContains(candidate)) {
          matchedSpans.add(candidate);
          searchProgress.traceMatched(candidate);
        }
        searchProgress.tracesAnalyzed(scannedCount, matchedSpans.size());
      }
    }

    private boolean isPageFull(int pageSize) {
      return matchedSpans.size() == pageSize;
    }

    private boolean isStopped() {
      return stopped;
    }

    private List<SpanRow> matchedSpans() {
      return List.copyOf(matchedSpans);
    }

    private int scannedCount() {
      return scannedCount;
    }

    /**
     * Tells whether the log contents of the candidate contain the text. The file shards of the
     * trace are each scanned once as a whole when the candidate needs them first.
     */
    private boolean traceContains(SpanRow candidate) {
      for (FileShard fileShard :
          fileShardsByTraceId.getOrDefault(candidate.getTraceId(), List.of())) {
        if (scannedFileShards.add(fileShard)) {
          scanFileShard(fileShard);
        }
        if (stopped) {
          return false;
        }
      }
      return matchedTraceIds.contains(candidate.getTraceId());
    }

    /**
     * Scans every line of the file shard for the text and remembers each candidate trace whose
     * lines contain it.
     */
    private void scanFileShard(FileShard fileShard) {
      try {
        logLinesIoService.pumpFileShardJson(fileShard, this::scanLine);
      } catch (Exception e) {
        log.warn("Failed to scan the lines of file shard {}", fileShard, e);
      }
      stopped = !searchProgress.isWatched();
    }

    /**
     * Scans one stored line for the text. Returns {@code false} to stop the scan once nobody
     * watches the search anymore; a line which cannot be scanned is skipped.
     */
    private boolean scanLine(String line) {
      if (!searchProgress.isWatched()) {
        return false;
      }
      // A line whose text has neither the text nor its escaped form cannot have it in any field,
      // so it does not have to be deserialized
      if (!needle.mayBeIn(line)) {
        return true;
      }
      try {
        LogEventData event = gson.fromJson(line, LogEventData.class);
        if (event != null
            && candidateTraceIds.contains(event.getTraceId())
            && eventContains(event, needle.textLower())) {
          matchedTraceIds.add(event.getTraceId());
        }
      } catch (Exception e) {
        log.warn("Error during log content scan", e);
      }
      return true;
    }

    /**
     * Returns {@code true} when the message of the event, or the class, the message or a stack
     * trace row of one of its exceptions, contains the text.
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
     * Returns {@code true} when the class, the message or a stack trace row of the exception
     * contains the text.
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
  }

  /**
   * The text a log-contents search looks for, prepared for the two checks a stored line has to
   * pass: a cheap one against the raw text of the line and the exact one against its fields.
   */
  private record LogSearchNeedle(String textLower, String jsonEscapedTextLower) {
    private LogSearchNeedle(String text) {
      this(text.toLowerCase(), jsonEscapedFormOf(text.toLowerCase()));
    }

    /**
     * Returns the text the way the storage writes it inside a JSON string. The storage serializes
     * with a {@code Gson} created by the plain builder, so the same one is used here.
     */
    private static String jsonEscapedFormOf(String textLower) {
      String json = new GsonBuilder().create().toJson(textLower);
      return json.substring(1, json.length() - 1);
    }

    /**
     * Tells whether the stored line can contain the text in one of its fields. The line is written
     * as JSON, where some characters of a field are escaped, so a field contains the text when the
     * line contains the text or its JSON-escaped form, ignoring case. A line which has neither does
     * not have to be deserialized.
     */
    private boolean mayBeIn(String storedLine) {
      String storedLineLower = storedLine.toLowerCase();
      return storedLineLower.contains(textLower) || storedLineLower.contains(jsonEscapedTextLower);
    }
  }

  /**
   * Outcome of the log-contents scan: how many candidate spans were analyzed (their log files read)
   * and the newest/oldest of them, regardless of whether they matched the searched substring
   */
  private record LogScanOutcome(int scannedCount, SpanRow youngestScanned, SpanRow oldestScanned) {}

  /**
   * One page of the index: the spans to show, newest first, and what the query learned about the
   * pages behind them. {@code hasMore} tells whether older traces may exist behind the page. The
   * other three components describe the scan of the log contents which selected the page: {@code
   * logScanTruncated} tells whether it stopped at the scan limit before the page was full, {@code
   * logScanOutcome} is {@code null} when no candidate was scanned, and {@code logScanStopped} tells
   * whether the scan stopped because nobody watched the search anymore.
   */
  private record SpansPage(
      List<SpanRow> spans,
      boolean hasMore,
      boolean logScanTruncated,
      LogScanOutcome logScanOutcome,
      boolean logScanStopped) {}
}
