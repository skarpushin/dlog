package org.dlog.webapp.db;

public class ServiceHealthReportItem {
  private String serviceName;
  private long tracesCount;
  private long exceptionCount;

  public long getExceptionCount() {
    return exceptionCount;
  }

  public void setExceptionCount(long exceptionCount) {
    this.exceptionCount = exceptionCount;
  }

  public String getServiceName() {
    return serviceName;
  }

  public void setServiceName(String serviceName) {
    this.serviceName = serviceName;
  }

  public long getTracesCount() {
    return tracesCount;
  }

  public void setTracesCount(long tracesCount) {
    this.tracesCount = tracesCount;
  }
}
