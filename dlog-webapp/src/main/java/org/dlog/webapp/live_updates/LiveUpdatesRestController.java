package org.dlog.webapp.live_updates;

import static org.dlog.webapp.traces_index.IndexFiltersResolver.resolve;

import com.google.common.base.Preconditions;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.dlog.webapp.security.DLogRoles;
import org.dlog.webapp.traces_index.IndexFilters;
import org.dlog.webapp.traces_index.TracesIndexService;
import org.dlog.webapp.utils.IndexPreferences;
import org.dlog.webapp.utils.TimeZones;
import org.springframework.security.access.annotation.Secured;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.summerb.security.api.Roles;

/**
 * Streams to a traces index page the traces which arrive while the page is shown, see {@link
 * LiveUpdatesRegistry}. The first event is named {@code sync} and carries the page as the server
 * renders it when the stream opens, as {@link IndexLiveSyncDto}; every later event is named {@code
 * rows} and carries the traces which arrived or changed since the last one, as {@link
 * IndexLiveRowsDto}; both as JSON.
 *
 * <p>The request of the stream carries the filters of the page as the request of the page does, and
 * it reads the timezone, the page size and the scan window from the same cookies.
 *
 * <p>{@code GET /api/traces/{traceId}/live-updates} streams to a trace page or span page the events
 * and spans which the trace stores while the page is shown. Its events are named {@code changes}
 * and carry {@link TraceLiveChangesDto} as JSON. The request tells the stream what the page shows,
 * with {@code span} and {@code recursive} as the page has them in its address, and how many events
 * of the trace the page holds, in {@code after}.
 */
@RestController
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG_READ})
public class LiveUpdatesRestController {

  /**
   * Asks a reverse proxy not to buffer the stream: a buffered stream would deliver the traces only
   * once the page goes away.
   */
  private static final String DISABLE_PROXY_BUFFERING_HEADER = "X-Accel-Buffering";

  private final LiveUpdatesRegistry liveUpdatesRegistry;
  private final TracesIndexService tracesIndexService;

  public LiveUpdatesRestController(
      LiveUpdatesRegistry liveUpdatesRegistry, TracesIndexService tracesIndexService) {
    this.liveUpdatesRegistry = liveUpdatesRegistry;
    this.tracesIndexService = tracesIndexService;
  }

  /**
   * Streams the traces which arrive for the first page under the filters, see the class comment.
   */
  @GetMapping("/api/traces-index/live-updates")
  public SseEmitter getTracesIndexLiveUpdates(
      HttpServletRequest request,
      HttpServletResponse response,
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
      @RequestParam(name = "log-contains", required = false) String filterByLogContains) {
    response.setHeader(DISABLE_PROXY_BUFFERING_HEADER, "no");
    // The stream brings the newest traces to the first page of the index, which has no cursor
    IndexFilters filters =
        resolve(
            TimeZones.resolve(timezoneCookie),
            fromDateTimeStr,
            tillDateTimeStr,
            filterByUser,
            filterByService,
            filterByTenantId,
            filterByAction,
            showNonRootSpans,
            onlyExceptions,
            showNoTraceId,
            filterByLogContains,
            null,
            null);
    IndexLiveRequest page = new IndexLiveRequest();
    page.setFilters(filters);
    page.setPageSize(IndexPreferences.resolvePageSize(pageSizeCookie));
    page.setScanLimit(IndexPreferences.resolveScanLimit(scanLimitCookie));
    page.setQuerySuffix(tracesIndexService.buildQuerySuffix(filters));
    return liveUpdatesRegistry.openIndexStream(page, request, response);
  }

  /**
   * Streams the events and spans which the trace stores while the page is shown, see the class
   * comment.
   */
  @GetMapping("/api/traces/{traceId}/live-updates")
  public SseEmitter getTraceLiveUpdates(
      @PathVariable("traceId") String traceId,
      HttpServletRequest request,
      HttpServletResponse response,
      @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId,
      @RequestParam(name = "after", required = false) Long knownEventCount,
      @RequestParam(name = "span", required = false) String focusSpanId,
      @RequestParam(name = "recursive", defaultValue = "false") boolean recursive) {
    response.setHeader(DISABLE_PROXY_BUFFERING_HEADER, "no");
    TraceLiveRequest page = new TraceLiveRequest();
    page.setTraceId(traceId);
    page.setFocusSpanId(focusSpanId);
    page.setRecursive(recursive);
    page.setKnownEventCount(eventsThePageHolds(lastEventId, knownEventCount));
    return liveUpdatesRegistry.openTraceStream(page, request, response);
  }

  /**
   * Returns how many events of the trace the page holds. A browser which connects again after its
   * stream broke names the last event it received, and that event counts the events of the trace
   * which went out; the {@code after} of the request belongs to the connection before.
   *
   * @param lastEventId the id of the last event the browser received; may be absent
   * @param knownEventCount the {@code after} of the request; must be a count when the browser did
   *     not name a last event
   */
  private static long eventsThePageHolds(String lastEventId, Long knownEventCount) {
    boolean browserNamedItsLastEvent = StringUtils.hasText(lastEventId);
    Preconditions.checkArgument(
        browserNamedItsLastEvent || (knownEventCount != null && knownEventCount >= 0),
        "after must be the number of events of the trace the page holds: " + knownEventCount);
    if (browserNamedItsLastEvent) {
      return Long.parseLong(lastEventId.trim());
    }
    return knownEventCount;
  }
}
