package org.dlog.webapp.live_updates;

import org.dlog.webapp.traces_index.IndexFilters;

/**
 * Describes one traces index page which watches for the traces which arrive while it is shown, see
 * {@link LiveUpdatesRegistry#openIndexStream}: the filters of the page, and what its stream needs
 * to render what arrives the way the page renders it.
 */
public class IndexLiveRequest {

  /** Holds the filters of the page, which decide whether an arriving trace fits the table. */
  private IndexFilters filters;

  /** Holds how many rows the table of the page shows at most. */
  private int pageSize;

  /** Holds the largest number of traces the log-contents search of the page analyzes. */
  private int scanLimit;

  /** Holds the filters as URL parameters, for the link of the page to the next page. */
  private String querySuffix;

  public IndexFilters getFilters() {
    return filters;
  }

  public void setFilters(IndexFilters filters) {
    this.filters = filters;
  }

  public int getPageSize() {
    return pageSize;
  }

  public void setPageSize(int pageSize) {
    this.pageSize = pageSize;
  }

  public int getScanLimit() {
    return scanLimit;
  }

  public void setScanLimit(int scanLimit) {
    this.scanLimit = scanLimit;
  }

  public String getQuerySuffix() {
    return querySuffix;
  }

  public void setQuerySuffix(String querySuffix) {
    this.querySuffix = querySuffix;
  }
}
