package org.dlog.webapp.live_updates;

import java.util.List;

/**
 * Carries to a traces index page the traces which arrived or changed since its last update: what
 * the page has to do to its table, and the lines of the page which change with it, rendered as the
 * page shows them.
 */
public class IndexLiveRowsDto {

  /**
   * Holds the rows which go on top of the table, newest first, each rendered as the page renders
   * it. A row whose span the table shows already leaves the table before the new row arrives.
   */
  private List<String> insertedRowsHtml;

  /**
   * Holds the ids of the spans whose rows leave the table because they fit the filters no longer.
   */
  private List<String> removedSpanIds;

  /**
   * Holds how many rows leave the table at its bottom, which is what makes room for the new rows.
   */
  private int removedBottomRows;

  /** Holds the lines above the table, rendered as the page shows them now. */
  private String summaryHtml;

  /** Holds the lines below the table, rendered as the page shows them now. */
  private String footerHtml;

  public List<String> getInsertedRowsHtml() {
    return insertedRowsHtml;
  }

  public void setInsertedRowsHtml(List<String> insertedRowsHtml) {
    this.insertedRowsHtml = insertedRowsHtml;
  }

  public List<String> getRemovedSpanIds() {
    return removedSpanIds;
  }

  public void setRemovedSpanIds(List<String> removedSpanIds) {
    this.removedSpanIds = removedSpanIds;
  }

  public int getRemovedBottomRows() {
    return removedBottomRows;
  }

  public void setRemovedBottomRows(int removedBottomRows) {
    this.removedBottomRows = removedBottomRows;
  }

  public String getSummaryHtml() {
    return summaryHtml;
  }

  public void setSummaryHtml(String summaryHtml) {
    this.summaryHtml = summaryHtml;
  }

  public String getFooterHtml() {
    return footerHtml;
  }

  public void setFooterHtml(String footerHtml) {
    this.footerHtml = footerHtml;
  }
}
