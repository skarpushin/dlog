package org.dlog.webapp.db.rest;

/**
 * Represents an exception instance recorded within a single trace, as returned by {@link
 * TraceExceptionsRestController}, which also explains the message chain example carried by each
 * item. {@code seenAt} is pre-formatted on the server side.
 */
public class TraceExceptionDto {
  private long exceptionId;
  private String seenAt;
  private String traceId;
  private String spanId;
  private String userId;
  private String serviceName;
  private String serviceVersion;
  private String action;
  private String messageChainExample;

  public long getExceptionId() {
    return exceptionId;
  }

  public void setExceptionId(long exceptionId) {
    this.exceptionId = exceptionId;
  }

  public String getSeenAt() {
    return seenAt;
  }

  public void setSeenAt(String seenAt) {
    this.seenAt = seenAt;
  }

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public String getSpanId() {
    return spanId;
  }

  public void setSpanId(String spanId) {
    this.spanId = spanId;
  }

  public String getUserId() {
    return userId;
  }

  public void setUserId(String userId) {
    this.userId = userId;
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

  public String getAction() {
    return action;
  }

  public void setAction(String action) {
    this.action = action;
  }

  public String getMessageChainExample() {
    return messageChainExample;
  }

  public void setMessageChainExample(String messageChainExample) {
    this.messageChainExample = messageChainExample;
  }
}
