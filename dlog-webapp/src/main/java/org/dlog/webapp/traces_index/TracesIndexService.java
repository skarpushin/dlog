package org.dlog.webapp.traces_index;

import java.util.Collection;
import java.util.List;
import org.dlog.webapp.db.rows.SpanRow;

/**
 * Provides the pages of the traces index: the newest traces under the filters of the page, and the
 * log-contents search over them, which reads the stored log files of the traces one by one.
 */
public interface TracesIndexService {

  /**
   * Tells whether the log-contents filter applies, which makes the page a search through the log
   * files. The filter applies when its text has at least four characters.
   */
  boolean searchesLogContents(IndexFilters filters);

  /**
   * Returns the page of the newest traces under the filters, continuing behind the keyset cursor of
   * the filters.
   *
   * @param filters the filters of the page
   * @param pageSize how many traces one page contains
   * @return the content of the page, never {@code null}
   */
  SpansListDto findNewestSpans(IndexFilters filters, int pageSize);

  /**
   * Returns the span rows with the given ids which the filters of the page select over the span
   * row, newest first, the way {@link #findNewestSpans} orders them. The log-contents filter reads
   * the stored lines of the traces, so it is left to the caller.
   *
   * @param filters the filters of the page
   * @param spanIds the ids of the spans to select among; must not be empty
   * @return the selected rows, newest first, an empty list when none of the spans is selected
   */
  List<SpanRow> findSpansAmong(IndexFilters filters, Collection<String> spanIds);

  /**
   * Searches the log files of the newest traces under the filters for the text of the log-contents
   * filter and returns the page of the matches. The search reports its progress and every match to
   * {@code searchProgress}, and it stops as soon as nobody watches it anymore.
   *
   * @param filters the filters of the page
   * @param pageSize how many traces one page contains
   * @param scanLimit the largest number of traces the search analyzes
   * @param searchProgress receives the progress of the search
   * @return the content of the page of the matches, never {@code null}
   */
  SpansListDto searchLogContents(
      IndexFilters filters, int pageSize, int scanLimit, LogSearchProgress searchProgress);

  /**
   * Returns the filters as URL parameters. Every parameter starts with {@code &amp;}, so that a
   * link appends them to the query of its own.
   */
  String buildQuerySuffix(IndexFilters filters);
}
