package org.dlog.webapp.live_updates;

import java.util.List;

/**
 * Brings the table of a traces index page up to date when its stream of live updates opens: the
 * page replaces its table and the lines around it with what the event carries.
 */
public class IndexLiveSyncDto {

  /** Holds the rows of the whole table, each rendered as the page renders it, newest first. */
  private List<String> rowsHtml;

  /** Holds the lines above the table, rendered as the page shows them. */
  private String summaryHtml;

  /** Holds the lines below the table, rendered as the page shows them. */
  private String footerHtml;

  public List<String> getRowsHtml() {
    return rowsHtml;
  }

  public void setRowsHtml(List<String> rowsHtml) {
    this.rowsHtml = rowsHtml;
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
