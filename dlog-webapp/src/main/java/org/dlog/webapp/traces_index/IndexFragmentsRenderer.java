package org.dlog.webapp.traces_index;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.ZoneId;
import org.dlog.webapp.db.rows.SpanRow;

/**
 * Renders the fragments of the traces index page which the log-contents search sends to the page
 * while it runs, see {@link LogSearchProgressRegistry}, and which the stream of live updates sends
 * to it, see {@link org.dlog.webapp.live_updates.LiveUpdatesRegistry}. The page includes the same
 * fragments when it renders itself, so every rendered fragment is the {@code <div>} or the row of
 * the page as the page would show it.
 */
public interface IndexFragmentsRenderer {

  /**
   * Renders the row of one trace of the list.
   *
   * @param span the trace to show
   * @param timezone the timezone the timestamps of the row are rendered in
   * @param showNonRootSpans whether the row shows the columns of a child span
   * @param request the request which serves the page; its links are resolved against it
   * @param response the response of the request
   * @return the rendered row
   */
  String renderTraceRow(
      SpanRow span,
      ZoneId timezone,
      boolean showNonRootSpans,
      HttpServletRequest request,
      HttpServletResponse response);

  /**
   * Renders the lines above the list of traces: what is shown and how far the log contents were
   * searched, and the switch which starts the live updates of the page.
   *
   * @param result the content of the page
   * @param scanLimit the largest number of traces the log-contents search analyzes
   * @param liveQuerySuffix the query string of the filters for the stream of live updates; {@code
   *     null} when the page offers no live updates, which is the case on a page behind the first
   *     one
   */
  String renderSummary(
      SpansListDto result,
      int scanLimit,
      String liveQuerySuffix,
      HttpServletRequest request,
      HttpServletResponse response);

  /**
   * Renders the lines above the list of traces which change as the shown traces change: how many
   * are shown and how far the log contents were searched. The switch of the live updates is not
   * part of it, so that the stream can replace these lines while the page watches it.
   *
   * @param result the content of the page
   * @param scanLimit the largest number of traces the log-contents search analyzes
   */
  String renderSummaryContent(
      SpansListDto result, int scanLimit, HttpServletRequest request, HttpServletResponse response);

  /**
   * Renders the lines below the list of traces, where the link to the next page continues the
   * search under the given id.
   *
   * @param result the content of the page
   * @param querySuffix the filters of the page as URL parameters, for the link to the next page
   * @param nextSearchId the id under which the next page watches its search; {@code null} when the
   *     next page is not watched
   */
  String renderFooter(
      SpansListDto result,
      String querySuffix,
      String nextSearchId,
      HttpServletRequest request,
      HttpServletResponse response);
}
