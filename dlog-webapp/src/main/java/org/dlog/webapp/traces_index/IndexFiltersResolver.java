package org.dlog.webapp.traces_index;

import com.google.common.base.Preconditions;
import java.time.ZoneId;

/**
 * Builds the filters of the traces index page from the parameters of a request. Every request which
 * serves the page or searches the log files on its behalf builds them this way.
 */
public final class IndexFiltersResolver {

  private IndexFiltersResolver() {}

  /**
   * Builds the filters from the parameters of a request as the handlers of the page and of its
   * log-contents search receive them. The filter values are taken as they are; a blank value means
   * that the filter is not applied.
   *
   * @param timezone the timezone the page renders timestamps in, which also resolves the date-time
   *     filters
   * @param fromDateTime the earliest finished time of the traces to list, {@code yyyy-MM-dd HH:mm}
   * @param tillDateTime the latest finished time of the traces to list, {@code yyyy-MM-dd HH:mm}
   * @param filterByUser the user id or the client IP of the traces to list; {@code *} stands for
   *     any user
   * @param filterByService the service name of the traces to list
   * @param filterByTenantId the tenant id of the traces to list
   * @param filterByAction the text the action of the traces to list contains
   * @param showNonRootSpans whether the traces list includes child spans
   * @param onlyExceptions whether only traces which recorded an exception are listed
   * @param showNoTraceId whether spans without a trace id are listed
   * @param filterByLogContains the text the log contents of the traces to list contain
   * @param olderThan the finished time of the oldest row of the page shown before; {@code null} for
   *     the first page
   * @param olderSpan the id of the oldest row of the page shown before, which breaks ties with
   *     {@code olderThan}
   * @return the filters, never {@code null}
   */
  public static IndexFilters resolve(
      ZoneId timezone,
      String fromDateTime,
      String tillDateTime,
      String filterByUser,
      String filterByService,
      String filterByTenantId,
      String filterByAction,
      boolean showNonRootSpans,
      boolean onlyExceptions,
      boolean showNoTraceId,
      String filterByLogContains,
      Long olderThan,
      String olderSpan) {
    Preconditions.checkNotNull(timezone, "timezone must not be null");
    IndexFilters ret = new IndexFilters();
    ret.setTimezone(timezone);
    ret.setFromDateTime(fromDateTime);
    ret.setTillDateTime(tillDateTime);
    ret.setFilterByUser(filterByUser);
    ret.setFilterByService(filterByService);
    ret.setFilterByTenantId(filterByTenantId);
    ret.setFilterByAction(filterByAction);
    ret.setShowNonRootSpans(showNonRootSpans);
    ret.setOnlyExceptions(onlyExceptions);
    ret.setShowNoTraceId(showNoTraceId);
    ret.setFilterByLogContains(filterByLogContains);
    ret.setOlderThan(olderThan);
    ret.setOlderSpan(olderSpan);
    return ret;
  }

  /**
   * Turns the parameters of the links to further pages, as {@code TracesIndexService} builds them
   * with a leading {@code &amp;}, into the query string which a stream of the page carries after
   * its address.
   *
   * @param querySuffix the filters as URL parameters, every one starting with {@code &amp;}
   * @return {@code ?} followed by the parameters, or an empty string when the page has no filters
   */
  public static String toStreamQuerySuffix(String querySuffix) {
    return querySuffix.isEmpty() ? "" : "?" + querySuffix.substring(1);
  }
}
