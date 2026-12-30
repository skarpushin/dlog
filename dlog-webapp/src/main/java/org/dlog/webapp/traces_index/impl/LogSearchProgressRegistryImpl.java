package org.dlog.webapp.traces_index.impl;

import com.google.common.base.Preconditions;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.traces_index.IndexFiltersResolver;
import org.dlog.webapp.traces_index.IndexFragmentsRenderer;
import org.dlog.webapp.traces_index.LogSearchCompletionDto;
import org.dlog.webapp.traces_index.LogSearchProgress;
import org.dlog.webapp.traces_index.LogSearchProgressDto;
import org.dlog.webapp.traces_index.LogSearchProgressRegistry;
import org.dlog.webapp.traces_index.LogSearchRequest;
import org.dlog.webapp.traces_index.SpansListDto;
import org.dlog.webapp.traces_index.TracesIndexService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Keeps one emitter per watched search. Every search runs on a thread of the search executor and
 * streams to its emitter while the page is connected. The emitter ends when the search finishes,
 * when the page stops the search or when the servlet container reports that the page went away;
 * each of them makes the search stop and be forgotten.
 */
public class LogSearchProgressRegistryImpl implements LogSearchProgressRegistry {

  /** Holds the shortest time between two progress events which reach the page. */
  public static final long PROGRESS_EVENT_INTERVAL_MILLIS = 100;

  /** Holds the longest search id a page may pass, see {@link #openProgressStream}. */
  public static final int MAX_SEARCH_ID_LENGTH = 64;

  /**
   * Holds the length of the ids which the registry generates for the searches of the next pages.
   */
  private static final int GENERATED_ID_LENGTH = 32;

  private static final String SEARCH_ACTION = "search log contents";
  private static final String PROGRESS_EVENT = "progress";
  private static final String MATCH_EVENT = "match";
  private static final String FINISHED_EVENT = "finished";

  private final Logger log = LoggerFactory.getLogger(getClass());

  private final TracesIndexService tracesIndexService;
  private final IndexFragmentsRenderer fragmentsRenderer;
  private final ExecutorService searchExecutor;
  private final LongSupplier currentTimeMillis;
  private final SecureRandom random = new SecureRandom();
  private final Map<String, LiveSearch> liveSearches = new ConcurrentHashMap<>();

  public LogSearchProgressRegistryImpl(
      TracesIndexService tracesIndexService,
      IndexFragmentsRenderer fragmentsRenderer,
      ExecutorService searchExecutor,
      LongSupplier currentTimeMillis) {
    Preconditions.checkNotNull(tracesIndexService, "tracesIndexService must not be null");
    Preconditions.checkNotNull(fragmentsRenderer, "fragmentsRenderer must not be null");
    Preconditions.checkNotNull(searchExecutor, "searchExecutor must not be null");
    Preconditions.checkNotNull(currentTimeMillis, "currentTimeMillis must not be null");
    this.tracesIndexService = tracesIndexService;
    this.fragmentsRenderer = fragmentsRenderer;
    this.searchExecutor = searchExecutor;
    this.currentTimeMillis = currentTimeMillis;
  }

  @Override
  public SseEmitter openProgressStream(
      String searchId,
      LogSearchRequest search,
      HttpServletRequest request,
      HttpServletResponse response) {
    Preconditions.checkArgument(StringUtils.hasText(searchId), "searchId must have text");
    Preconditions.checkArgument(
        searchId.length() <= MAX_SEARCH_ID_LENGTH,
        "searchId must not be longer than " + MAX_SEARCH_ID_LENGTH + " characters: " + searchId);
    Preconditions.checkNotNull(search, "search must not be null");
    Preconditions.checkNotNull(request, "request must not be null");
    Preconditions.checkNotNull(response, "response must not be null");
    // No timeout: a long search must not be cut short, the search itself bounds the stream
    SseEmitter emitter = new SseEmitter(0L);
    LiveSearch liveSearch = new LiveSearch(searchId, emitter, search, request, response);
    LiveSearch previous = liveSearches.put(searchId, liveSearch);
    if (previous != null) {
      previous.stop();
    }
    emitter.onCompletion(liveSearch::browserDisconnected);
    emitter.onTimeout(liveSearch::browserDisconnected);
    emitter.onError(failure -> liveSearch.browserDisconnected());
    // The search logs into a span nested in the span of this request, see DLogContextHolder
    Runnable searchTask =
        DLogContextHolder.nestedSpanRunner()
            .withLogger(log)
            .wrapNoThrow(SEARCH_ACTION, liveSearch::run);
    searchExecutor.execute(searchTask);
    return emitter;
  }

  @Override
  public void stopSearch(String searchId) {
    LiveSearch liveSearch = StringUtils.hasText(searchId) ? liveSearches.get(searchId) : null;
    if (liveSearch != null) {
      liveSearch.stop();
    }
  }

  /** Generates the id under which the next page of a search watches the search of that page. */
  private String generateSearchId() {
    byte[] bytes = new byte[GENERATED_ID_LENGTH / 2];
    random.nextBytes(bytes);
    StringBuilder ret = new StringBuilder(GENERATED_ID_LENGTH);
    for (byte b : bytes) {
      ret.append(String.format("%02x", b));
    }
    return ret.toString();
  }

  private static LogSearchProgressDto startedProgress(int scanLimit) {
    LogSearchProgressDto ret = new LogSearchProgressDto();
    ret.setScanLimit(scanLimit);
    ret.setMessage(
        "Log contents are being searched: at most "
            + count(scanLimit, "trace", "traces")
            + " will be analyzed.");
    return ret;
  }

  private static LogSearchProgressDto progress(int scannedCount, int scanLimit, int matchedCount) {
    LogSearchProgressDto ret = new LogSearchProgressDto();
    ret.setScannedCount(scannedCount);
    ret.setScanLimit(scanLimit);
    String matches = matchedCount == 0 ? "no matches" : count(matchedCount, "match", "matches");
    ret.setMessage(
        "Log contents are being searched: "
            + scannedCount
            + " of at most "
            + scanLimit
            + " traces analyzed, "
            + matches
            + " found so far.");
    return ret;
  }

  /** Returns the count followed by the thing counted in its singular or plural form. */
  private static String count(int count, String singular, String plural) {
    return count + " " + (count == 1 ? singular : plural);
  }

  /**
   * One watched search. It streams the progress of the search and the traces it finds to the page
   * while the page is connected, and remembers when it sent the last report, so that a search
   * faster than {@link #PROGRESS_EVENT_INTERVAL_MILLIS} per trace does not flood the stream.
   */
  private final class LiveSearch implements LogSearchProgress {
    private final String searchId;
    private final SseEmitter emitter;
    private final LogSearchRequest search;
    private final HttpServletRequest request;
    private final HttpServletResponse response;
    private final AtomicBoolean connected = new AtomicBoolean(true);
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);

    /** Holds when the last report was sent; guarded by {@code this}. */
    private long lastReportSentAtMillis;

    private int scanLimit;

    private LiveSearch(
        String searchId,
        SseEmitter emitter,
        LogSearchRequest search,
        HttpServletRequest request,
        HttpServletResponse response) {
      this.searchId = searchId;
      this.emitter = emitter;
      this.search = search;
      this.request = request;
      this.response = response;
    }

    @Override
    public boolean isWatched() {
      return connected.get() && !stopRequested.get();
    }

    @Override
    public synchronized void searchStarted(int scanLimit) {
      this.scanLimit = scanLimit;
      sendEvent(progressEvent(startedProgress(scanLimit)));
      lastReportSentAtMillis = currentTimeMillis.getAsLong();
    }

    @Override
    public synchronized void tracesAnalyzed(int scannedCount, int matchedCount) {
      long now = currentTimeMillis.getAsLong();
      if (now - lastReportSentAtMillis >= PROGRESS_EVENT_INTERVAL_MILLIS) {
        sendEvent(progressEvent(progress(scannedCount, scanLimit, matchedCount)));
        lastReportSentAtMillis = now;
      }
    }

    @Override
    public void traceMatched(SpanRow span) {
      if (pageIsGone()) {
        return;
      }
      ZoneId timezone = search.getFilters().getTimezone();
      String rowHtml =
          fragmentsRenderer.renderTraceRow(
              span, timezone, search.getFilters().isShowNonRootSpans(), request, response);
      sendEvent(SseEmitter.event().name(MATCH_EVENT).data(rowHtml, MediaType.TEXT_HTML));
    }

    /** Runs the search on a thread of the search executor and ends the stream with its outcome. */
    private void run() {
      try {
        SpansListDto result =
            tracesIndexService.searchLogContents(
                search.getFilters(), search.getPageSize(), search.getScanLimit(), this);
        if (pageIsGone()) {
          emitter.complete();
        } else {
          sendFinished(result);
        }
      } catch (Exception e) {
        // The stream cannot show the lines which complete the page: the page loads itself again
        // without watching the search
        emitter.completeWithError(e);
        throw new IllegalStateException("The log contents search " + searchId + " failed", e);
      } finally {
        forget();
      }
    }

    /**
     * Tells whether the page went away. Its stream renders nothing anymore then: the servlet
     * container may have recycled the request of the stream.
     */
    private boolean pageIsGone() {
      return !connected.get();
    }

    private void sendFinished(SpansListDto result) {
      String nextSearchId = result.isHasMore() ? generateSearchId() : null;
      LogSearchCompletionDto completion = new LogSearchCompletionDto();
      completion.setSummaryHtml(
          fragmentsRenderer.renderSummary(
              result, search.getScanLimit(), liveQuerySuffix(), request, response));
      completion.setFooterHtml(
          fragmentsRenderer.renderFooter(
              result, search.getQuerySuffix(), nextSearchId, request, response));
      sendEvent(
          SseEmitter.event().name(FINISHED_EVENT).data(completion, MediaType.APPLICATION_JSON));
      emitter.complete();
    }

    /** Makes the search stop; the stream stays open and ends with the lines of the stopped page. */
    private void stop() {
      stopRequested.set(true);
    }

    /**
     * Returns the query string of the filters for the stream of live updates of the page once the
     * search is over; {@code null} on a page behind the first one, which offers no live updates.
     */
    private String liveQuerySuffix() {
      return search.getFilters().getOlderThan() == null
          ? IndexFiltersResolver.toStreamQuerySuffix(search.getQuerySuffix())
          : null;
    }

    /** Forgets the search, which is what the page going away or the stream ending requires. */
    private void browserDisconnected() {
      connected.set(false);
      forget();
    }

    private void forget() {
      liveSearches.remove(searchId, this);
    }

    private SseEmitter.SseEventBuilder progressEvent(LogSearchProgressDto progress) {
      return SseEmitter.event().name(PROGRESS_EVENT).data(progress, MediaType.APPLICATION_JSON);
    }

    private synchronized void sendEvent(SseEmitter.SseEventBuilder event) {
      if (pageIsGone()) {
        return;
      }
      try {
        emitter.send(event);
      } catch (IOException | IllegalStateException e) {
        // The page went away: the servlet container reports it through the callbacks of the
        // emitter as well
        log.debug("The stream of log search {} ended", searchId, e);
        browserDisconnected();
      }
    }
  }
}
