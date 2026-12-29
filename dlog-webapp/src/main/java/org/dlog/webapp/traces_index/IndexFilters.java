package org.dlog.webapp.traces_index;

import java.time.ZoneId;

/**
 * Holds the filters of the traces index page as a request carries them. The filter values are the
 * raw parameters of the request; the timezone is the one the page renders timestamps in, which also
 * resolves the date-time filters.
 */
public class IndexFilters {

  /**
   * Holds the earliest finished time of the spans to list, {@code yyyy-MM-dd HH:mm}; may be blank.
   */
  private String fromDateTime;

  /**
   * Holds the latest finished time of the spans to list, {@code yyyy-MM-dd HH:mm}; may be blank.
   */
  private String tillDateTime;

  private String filterByUser;
  private String filterByService;
  private String filterByTenantId;
  private String filterByAction;
  private boolean showNonRootSpans;
  private boolean onlyExceptions;
  private boolean showNoTraceId;
  private String filterByLogContains;

  /**
   * Holds the finished time of the oldest row of the page shown before; {@code null} for the first
   * page.
   */
  private Long olderThan;

  /**
   * Holds the id of the oldest row of the page shown before, which breaks ties with {@link
   * #olderThan}.
   */
  private String olderSpan;

  private ZoneId timezone;

  public String getFromDateTime() {
    return fromDateTime;
  }

  public void setFromDateTime(String fromDateTime) {
    this.fromDateTime = fromDateTime;
  }

  public String getTillDateTime() {
    return tillDateTime;
  }

  public void setTillDateTime(String tillDateTime) {
    this.tillDateTime = tillDateTime;
  }

  public String getFilterByUser() {
    return filterByUser;
  }

  public void setFilterByUser(String filterByUser) {
    this.filterByUser = filterByUser;
  }

  public String getFilterByService() {
    return filterByService;
  }

  public void setFilterByService(String filterByService) {
    this.filterByService = filterByService;
  }

  public String getFilterByTenantId() {
    return filterByTenantId;
  }

  public void setFilterByTenantId(String filterByTenantId) {
    this.filterByTenantId = filterByTenantId;
  }

  public String getFilterByAction() {
    return filterByAction;
  }

  public void setFilterByAction(String filterByAction) {
    this.filterByAction = filterByAction;
  }

  public boolean isShowNonRootSpans() {
    return showNonRootSpans;
  }

  public void setShowNonRootSpans(boolean showNonRootSpans) {
    this.showNonRootSpans = showNonRootSpans;
  }

  public boolean isOnlyExceptions() {
    return onlyExceptions;
  }

  public void setOnlyExceptions(boolean onlyExceptions) {
    this.onlyExceptions = onlyExceptions;
  }

  public boolean isShowNoTraceId() {
    return showNoTraceId;
  }

  public void setShowNoTraceId(boolean showNoTraceId) {
    this.showNoTraceId = showNoTraceId;
  }

  public String getFilterByLogContains() {
    return filterByLogContains;
  }

  public void setFilterByLogContains(String filterByLogContains) {
    this.filterByLogContains = filterByLogContains;
  }

  public Long getOlderThan() {
    return olderThan;
  }

  public void setOlderThan(Long olderThan) {
    this.olderThan = olderThan;
  }

  public String getOlderSpan() {
    return olderSpan;
  }

  public void setOlderSpan(String olderSpan) {
    this.olderSpan = olderSpan;
  }

  public ZoneId getTimezone() {
    return timezone;
  }

  public void setTimezone(ZoneId timezone) {
    this.timezone = timezone;
  }
}
