package org.dlog.webapp.db.rows;

import org.summerb.easycrud.row.HasAutoincrementId;

/** Represents a recording of the fact that an exception occurred in a specific trace or span. */
public class ExceptionInstanceRow implements HasAutoincrementId {
  private Long id;

  /** References {@link ExceptionHashRow}. */
  private long exceptionId;

  private long seenAt;

  private String traceId;

  /** References {@link SpanRow}. */
  private String spanId;

  private String userId;
  private String serviceName;
  private String serviceVersion;
  private String action;

  @Override
  public Long getId() {
    return id;
  }

  @Override
  public void setId(Long id) {
    this.id = id;
  }

  public long getSeenAt() {
    return seenAt;
  }

  public void setSeenAt(long seenAt) {
    this.seenAt = seenAt;
  }

  public String getServiceName() {
    return serviceName;
  }

  public void setServiceName(String serviceName) {
    this.serviceName = serviceName;
  }

  public String getServiceVersion() {
    return serviceVersion;
  }

  public void setServiceVersion(String serviceVersion) {
    this.serviceVersion = serviceVersion;
  }

  public String getSpanId() {
    return spanId;
  }

  public void setSpanId(String spanId) {
    this.spanId = spanId;
  }

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public String getUserId() {
    return userId;
  }

  public void setUserId(String user) {
    this.userId = user;
  }

  public long getExceptionId() {
    return exceptionId;
  }

  public void setExceptionId(long exceptionId) {
    this.exceptionId = exceptionId;
  }

  public String getAction() {
    return action;
  }

  public void setAction(String action) {
    this.action = action;
  }
}
