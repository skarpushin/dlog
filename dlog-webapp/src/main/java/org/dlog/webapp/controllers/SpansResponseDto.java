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

  /** True when the log-contents search scanned as many spans as the user-selected window allows */
  private boolean logScanTruncated;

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
