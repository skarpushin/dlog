package org.dlog.webapp.traces_index;

import org.dlog.webapp.db.rows.SpanRow;

/**
 * Receives the progress of a search which nobody watches: nothing is reported and the search runs
 * until it ends on its own.
 */
public final class LogSearchProgressNoOpImpl implements LogSearchProgress {

  public static final LogSearchProgressNoOpImpl INSTANCE = new LogSearchProgressNoOpImpl();

  private LogSearchProgressNoOpImpl() {}

  @Override
  public boolean isWatched() {
    return true;
  }

  @Override
  public void searchStarted(int scanLimit) {}

  @Override
  public void tracesAnalyzed(int scannedCount, int matchedCount) {}

  @Override
  public void traceMatched(SpanRow span) {}
}
