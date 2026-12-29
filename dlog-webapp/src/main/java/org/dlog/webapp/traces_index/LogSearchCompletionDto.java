package org.dlog.webapp.traces_index;

/**
 * Ends the stream of a log-contents search with the parts of the page which the search completes:
 * the lines above and below the list of traces, rendered as the page would show them once the
 * search is over.
 */
public class LogSearchCompletionDto {

  /**
   * Holds the rendered lines above the list of traces: what is shown and how far the log contents
   * were searched.
   */
  private String summaryHtml;

  /**
   * Holds the rendered lines below the list of traces, where the link to the next page continues
   * the search.
   */
  private String footerHtml;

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
