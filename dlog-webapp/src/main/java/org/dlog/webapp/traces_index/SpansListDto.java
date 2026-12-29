package org.dlog.webapp.traces_index;

import java.time.ZoneId;
import java.util.List;
import org.dlog.webapp.db.rows.SpanRow;

/**
 * Represents the content of the traces index page.
 *
 * <p>Paging is keyset-based. When {@code hasMore} is true, {@code olderThanFinishedAt}/{@code
 * olderThanSpanId} point at the oldest row of this page, so the next page continues strictly behind
 * it. The response carries no total count.
 *
 * <p>A page whose log-contents search is still running carries no traces: the page receives them
 * from the stream of the search while it is shown, see {@link LogSearchProgressRegistry}.
 */
public class SpansListDto {
  private ZoneId timezone;

  /** Holds how many rows a page contains (user preference from the {@code page-size} cookie). */
  private int pageSize;

  /**
   * Is {@code true} while the log-contents search of this page runs in the background: the page
   * receives the traces it finds, and the lines which summarize the search, from the stream of the
   * search under {@link #searchId}.
   */
  private boolean logSearchInProgress;

  /** Holds the id under which the page watches the running log-contents search; blank otherwise. */
  private String searchId;

  /**
   * Is {@code true} when a full page was returned, so older traces may exist and the "next page"
   * link is offered.
   */
  private boolean hasMore;

  /**
   * Is {@code true} when the log-contents search scanned as many spans as the user-selected window
   * allows without collecting a full page of matches.
   */
  private boolean logScanTruncated;

  /**
   * Is {@code true} when the log-contents search stopped before the page was full because the
   * browser which watched it stopped waiting for the result: the page was closed or left, or the
   * search was stopped from the page. The reported matches and the covered time span are those of
   * the part of the search which did run.
   */
  private boolean logScanStopped;

  /**
   * Holds how many candidate spans the log-contents search analyzed (their log files were read),
   * regardless of whether they matched the searched substring; {@code 0} when no log-contents
   * search was performed.
   */
  private int logScanScannedCount;

  /**
   * Holds the formatted finishedAt of the newest trace analyzed by the log-contents search;
   * together with {@code logScanOldestFinishedAt} it bounds the time span covered by that search.
   */
  private String logScanYoungestFinishedAt;

  /**
   * Holds the formatted finishedAt of the oldest trace analyzed by the log-contents search, even
   * when it did not match the searched substring; together with {@code logScanYoungestFinishedAt}
   * it bounds the time span covered by that search.
   */
  private String logScanOldestFinishedAt;

  /**
   * Holds the finishedAt of the oldest row of this page; the next page starts strictly behind it.
   */
  private long olderThanFinishedAt;

  /**
   * Holds the id of the oldest row of this page, which tie-breaks spans sharing {@code
   * olderThanFinishedAt}, because a plain "finishedAt older than the boundary" predicate would
   * silently skip tied rows.
   */
  private String olderThanSpanId;

  /** Holds the time between the newest and the oldest displayed rows in a human-readable form. */
  private String displayedTimeSpan;

  /** Holds the spans of this page, newest first; the list is empty when no trace matches. */
  private List<SpanRow> items;

  public ZoneId getTimezone() {
    return timezone;
  }

  public void setTimezone(ZoneId timezone) {
    this.timezone = timezone;
  }

  public int getPageSize() {
    return pageSize;
  }

  public void setPageSize(int pageSize) {
    this.pageSize = pageSize;
  }

  public boolean isLogSearchInProgress() {
    return logSearchInProgress;
  }

  public void setLogSearchInProgress(boolean logSearchInProgress) {
    this.logSearchInProgress = logSearchInProgress;
  }

  public String getSearchId() {
    return searchId;
  }

  public void setSearchId(String searchId) {
    this.searchId = searchId;
  }

  public boolean isHasMore() {
    return hasMore;
  }

  public void setHasMore(boolean hasMore) {
    this.hasMore = hasMore;
  }

  public boolean isLogScanTruncated() {
    return logScanTruncated;
  }

  public void setLogScanTruncated(boolean logScanTruncated) {
    this.logScanTruncated = logScanTruncated;
  }

  public boolean isLogScanStopped() {
    return logScanStopped;
  }

  public void setLogScanStopped(boolean logScanStopped) {
    this.logScanStopped = logScanStopped;
  }

  public int getLogScanScannedCount() {
    return logScanScannedCount;
  }

  public void setLogScanScannedCount(int logScanScannedCount) {
    this.logScanScannedCount = logScanScannedCount;
  }

  public String getLogScanYoungestFinishedAt() {
    return logScanYoungestFinishedAt;
  }

  public void setLogScanYoungestFinishedAt(String logScanYoungestFinishedAt) {
    this.logScanYoungestFinishedAt = logScanYoungestFinishedAt;
  }

  public String getLogScanOldestFinishedAt() {
    return logScanOldestFinishedAt;
  }

  public void setLogScanOldestFinishedAt(String logScanOldestFinishedAt) {
    this.logScanOldestFinishedAt = logScanOldestFinishedAt;
  }

  public long getOlderThanFinishedAt() {
    return olderThanFinishedAt;
  }

  public void setOlderThanFinishedAt(long olderThanFinishedAt) {
    this.olderThanFinishedAt = olderThanFinishedAt;
  }

  public String getOlderThanSpanId() {
    return olderThanSpanId;
  }

  public void setOlderThanSpanId(String olderThanSpanId) {
    this.olderThanSpanId = olderThanSpanId;
  }

  public String getDisplayedTimeSpan() {
    return displayedTimeSpan;
  }

  public void setDisplayedTimeSpan(String displayedTimeSpan) {
    this.displayedTimeSpan = displayedTimeSpan;
  }

  public List<SpanRow> getItems() {
    return items;
  }

  public void setItems(List<SpanRow> items) {
    this.items = items;
  }
}
