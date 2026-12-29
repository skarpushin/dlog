package org.dlog.webapp.traces_index;

import org.dlog.webapp.db.rows.SpanRow;

/**
 * Reports the progress of one log-contents search of the traces index page to the page which
 * watches the search, see {@link LogSearchProgressRegistry}. The search calls the methods from its
 * own thread while the connection to the page may end on a thread of the servlet container, so any
 * method may be called concurrently with any other.
 */
public interface LogSearchProgress {

  /**
   * Tells whether the page which watches the search still waits for it. The search stops as soon as
   * it does not, because nobody is left to see its result.
   */
  boolean isWatched();

  /**
   * Reports that the search started.
   *
   * @param scanLimit the largest number of traces the search analyzes
   */
  void searchStarted(int scanLimit);

  /**
   * Reports how far the search got. Reports which follow each other too quickly are dropped: the
   * page shows the latest state of the search rather than every single analyzed trace.
   *
   * @param scannedCount how many traces the search analyzed so far
   * @param matchedCount how many of the analyzed traces matched the searched text
   */
  void tracesAnalyzed(int scannedCount, int matchedCount);

  /** Reports a trace whose log contents contain the searched text. */
  void traceMatched(SpanRow span);
}
