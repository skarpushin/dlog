package org.dlog.webapp.traces_index;

/**
 * Describes one log-contents search of the traces index page which a page watches: what the search
 * searches, and what the page needs to show what the search finds.
 */
public class LogSearchRequest {

  /** Holds the filters of the page which started the search. */
  private IndexFilters filters;

  /** Holds how many traces one page of the results contains. */
  private int pageSize;

  /** Holds the largest number of traces the search analyzes. */
  private int scanLimit;

  /**
   * Holds the filters as URL parameters, for the link of the page to the next page of the search.
   */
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
