package org.dlog.webapp.traces_index;

import static org.dlog.webapp.traces_index.IndexFiltersResolver.resolve;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.dlog.webapp.security.DLogRoles;
import org.dlog.webapp.utils.IndexPreferences;
import org.dlog.webapp.utils.TimeZones;
import org.springframework.security.access.annotation.Secured;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.summerb.security.api.Roles;

/**
 * Streams the log-contents search of a traces index page to the page which watches it, see {@link
 * LogSearchProgressRegistry}. The events named {@code progress} carry {@link LogSearchProgressDto}
 * as JSON, the events named {@code match} carry the rendered row of one trace as HTML, and the last
 * event is named {@code finished} and carries {@link LogSearchCompletionDto} as JSON.
 *
 * <p>The request of the stream carries the filters of the page as the request of the page does, and
 * it reads the timezone, the page size and the scan window from the same cookies.
 */
@RestController
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG_READ})
public class LogSearchProgressRestController {

  /**
   * Asks a reverse proxy not to buffer the stream: a buffered stream would deliver the traces and
   * the progress only once the search is over.
   */
  private static final String DISABLE_PROXY_BUFFERING_HEADER = "X-Accel-Buffering";

  private final LogSearchProgressRegistry logSearchProgressRegistry;
  private final TracesIndexService tracesIndexService;

  public LogSearchProgressRestController(
      LogSearchProgressRegistry logSearchProgressRegistry, TracesIndexService tracesIndexService) {
    this.logSearchProgressRegistry = logSearchProgressRegistry;
    this.tracesIndexService = tracesIndexService;
  }

  /** Streams the search which the page watches under the given id, see the class comment. */
  @GetMapping("/api/log-searches/{searchId}/progress")
  public SseEmitter getLogSearchProgress(
      @PathVariable("searchId") String searchId,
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
      @RequestParam(name = "log-contains", required = false) String filterByLogContains,
      @RequestParam(name = "older-than", required = false) Long olderThan,
      @RequestParam(name = "older-span", required = false) String olderSpan) {
    response.setHeader(DISABLE_PROXY_BUFFERING_HEADER, "no");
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
            olderThan,
            olderSpan);
    LogSearchRequest search = new LogSearchRequest();
    search.setFilters(filters);
    search.setPageSize(IndexPreferences.resolvePageSize(pageSizeCookie));
    search.setScanLimit(IndexPreferences.resolveScanLimit(scanLimitCookie));
    search.setQuerySuffix(tracesIndexService.buildQuerySuffix(filters));
    return logSearchProgressRegistry.openProgressStream(searchId, search, request, response);
  }

  /** Stops the search which the page watches under the given id. */
  @DeleteMapping("/api/log-searches/{searchId}")
  public void stopLogSearch(@PathVariable("searchId") String searchId) {
    logSearchProgressRegistry.stopSearch(searchId);
  }
}
