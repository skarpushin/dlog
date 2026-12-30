package org.dlog.webapp.controllers;

import static org.dlog.webapp.traces_index.IndexFiltersResolver.resolve;

import java.time.ZoneId;
import java.util.List;
import org.dlog.webapp.security.DLogRoles;
import org.dlog.webapp.traces_index.IndexFilters;
import org.dlog.webapp.traces_index.IndexFiltersResolver;
import org.dlog.webapp.traces_index.LogSearchProgressNoOpImpl;
import org.dlog.webapp.traces_index.LogSearchProgressRegistry;
import org.dlog.webapp.traces_index.SpansListDto;
import org.dlog.webapp.traces_index.TracesIndexService;
import org.dlog.webapp.utils.IndexPreferences;
import org.dlog.webapp.utils.TimeZones;
import org.springframework.security.access.annotation.Secured;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.summerb.security.api.Roles;

/**
 * Serves the index page of the WebUI: the traces of the logs index under the filters of the page,
 * in pages which continue behind the oldest trace shown. A page whose log contents are searched by
 * a browser which watches the search is answered before the search runs: the page receives the
 * traces the search finds, and the lines which complete it, from the stream of the search, see
 * {@link LogSearchProgressRegistry}. The first page can also watch for the traces which arrive
 * while it is shown, see {@link org.dlog.webapp.live_updates.LiveUpdatesRegistry}. The trace and
 * the span pages are served by {@link TraceController}.
 */
@Controller
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG_READ})
public class IndexController {
  private final TracesIndexService tracesIndexService;

  public IndexController(TracesIndexService tracesIndexService) {
    this.tracesIndexService = tracesIndexService;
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
      @RequestParam(name = "older-span", required = false) String olderSpan,
      @RequestParam(name = "search-id", required = false) String searchId) {

    ZoneId tz = TimeZones.resolve(timezoneCookie);
    int pageSize = IndexPreferences.resolvePageSize(pageSizeCookie);
    int scanLimit = IndexPreferences.resolveScanLimit(scanLimitCookie);
    IndexFilters filters =
        resolve(
            tz,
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

    setModelAttributes(model, filters);
    String querySuffix = tracesIndexService.buildQuerySuffix(filters);
    model.addAttribute("querySuffix", querySuffix);
    model.addAttribute("pageSize", pageSize);
    model.addAttribute("pageSizeOptions", IndexPreferences.PAGE_SIZE_OPTIONS);
    model.addAttribute("scanLimit", scanLimit);
    model.addAttribute("scanLimitOptions", IndexPreferences.SCAN_LIMIT_OPTIONS);

    SpansListDto result = findPageContent(filters, pageSize, scanLimit, searchId);
    model.addAttribute("result", result);
    // Both streams of the page carry the filters of the page in their address
    String streamQuerySuffix = IndexFiltersResolver.toStreamQuerySuffix(querySuffix);
    if (result.isLogSearchInProgress()) {
      model.addAttribute("streamQuerySuffix", streamQuerySuffix);
    }
    // Live updates bring the newest traces to the first page; a later page shows a fixed window
    // behind its cursor
    model.addAttribute(
        "liveQuerySuffix", filters.getOlderThan() == null ? streamQuerySuffix : null);
    return "index";
  }

  /**
   * Finds the content of the page. A log-contents filter needs the log files of the traces to be
   * read: a page which watches its search is answered before the search runs and receives it from
   * the stream of the search, any other page waits for the search to end.
   */
  private SpansListDto findPageContent(
      IndexFilters filters, int pageSize, int scanLimit, String searchId) {
    SpansListDto ret;
    if (!tracesIndexService.searchesLogContents(filters)) {
      ret = tracesIndexService.findNewestSpans(filters, pageSize);
    } else if (StringUtils.hasText(searchId)) {
      ret = pageWatchingSearch(searchId, filters.getTimezone(), pageSize);
    } else {
      ret =
          tracesIndexService.searchLogContents(
              filters, pageSize, scanLimit, LogSearchProgressNoOpImpl.INSTANCE);
    }
    return ret;
  }

  /**
   * Builds the page which watches a search: it carries no trace until the stream of the search
   * sends the ones it finds.
   */
  private static SpansListDto pageWatchingSearch(String searchId, ZoneId tz, int pageSize) {
    SpansListDto ret = new SpansListDto();
    ret.setLogSearchInProgress(true);
    ret.setSearchId(searchId);
    ret.setTimezone(tz);
    ret.setPageSize(pageSize);
    ret.setItems(List.of());
    return ret;
  }

  private static void setModelAttributes(Model model, IndexFilters filters) {
    model.addAttribute("fromDateTime", filters.getFromDateTime());
    model.addAttribute("tillDateTime", filters.getTillDateTime());
    model.addAttribute("filterByUser", filters.getFilterByUser());
    model.addAttribute("filterByService", filters.getFilterByService());
    model.addAttribute("filterByTenantId", filters.getFilterByTenantId());
    model.addAttribute("filterByAction", filters.getFilterByAction());
    model.addAttribute("showNonRootSpans", filters.isShowNonRootSpans());
    model.addAttribute("onlyExceptions", filters.isOnlyExceptions());
    model.addAttribute("showNoTraceId", filters.isShowNoTraceId());
    model.addAttribute("filterByLogContains", filters.getFilterByLogContains());
  }
}
