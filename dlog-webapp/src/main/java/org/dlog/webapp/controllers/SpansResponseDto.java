package org.dlog.webapp.controllers;

import java.time.ZoneId;
import java.util.List;

/**
 * The traces index page content.
 *
 * <p>Keyset-paged: when {@code hasMore} is true, {@code olderThanFinishedAt}/{@code
 * olderThanSpanId} point at the oldest row of this page, so the next page continues strictly behind
 * it. There is no total count on purpose: counting the whole filtered set on every page view is the
 * most expensive part of the old offset-based pagination.
 */
public class SpansResponseDto {
  private ZoneId timezone;

  /** How many rows a page holds (user preference from the {@code page-size} cookie) */
  private int pageSize;

  /** True when a full page was returned, so older traces may exist: offer the "next page" link */
  private boolean hasMore;

  /**
   * True when the log-contents search scanned as many spans as the user-selected window allows
   * without collecting a full page of matches
   */
  private boolean logScanTruncated;

  /**
   * How many candidate spans were analyzed by the log-contents search (their log files read),
   * regardless of whether they matched the searched substring; {@code 0} when no log-contents
   * search was performed
   */
  private int logScanScannedCount;

  /**
   * finishedAt of the newest trace analyzed by the log-contents search (formatted): together with
   * {@code logScanOldestFinishedAt} it bounds the time span covered by that search
   */
  private String logScanYoungestFinishedAt;

  /**
   * finishedAt of the oldest trace analyzed by the log-contents search (formatted), even when it
   * did not match the searched substring: together with {@code logScanYoungestFinishedAt} it bounds
   * the time span covered by that search
   */
  private String logScanOldestFinishedAt;

  /** finishedAt of the oldest row of this page: the next page starts strictly behind it */
  private long olderThanFinishedAt;

  /** id of the oldest row of this page: tie-break for spans sharing {@code olderThanFinishedAt} */
  private String olderThanSpanId;

  /** Time between the newest and the oldest displayed rows in a human-readable form */
  private String displayedTimeSpan;

  private List<SpanDto> items;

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

  public List<SpanDto> getItems() {
    return items;
  }

  public void setItems(List<SpanDto> items) {
    this.items = items;
  }
}
