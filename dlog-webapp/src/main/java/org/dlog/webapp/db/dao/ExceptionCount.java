package org.dlog.webapp.db.dao;

public class ExceptionCount {
  private long exceptionId;
  private long count;

  public long getCount() {
    return count;
  }

  public void setCount(long count) {
    this.count = count;
  }

  public long getExceptionId() {
    return exceptionId;
  }

  public void setExceptionId(long exceptionId) {
    this.exceptionId = exceptionId;
  }
}
