package org.dlog.shared.dto;

import java.io.Serializable;

public class LogEventData implements Serializable {
  /**
   * Correlation ID that is common to all log lines of one operation across all services and
   * boundaries.
   */
  private String traceId;

  /**
   * Identifier of the current service or logical boundary. A new span ID is created for each
   * request to another service and for each new span that a service opens within one operation. For
   * a root span the span ID equals the trace ID.
   */
  private String spanId;

  /** ID of a parent span which spawned this span. For a root span this field is {@code null}. */
  private String parentSpanId;

  /** Milliseconds since the epoch, in UTC. */
  private long timeStamp;

  /**
   * IP address from which the request came; {@code null} when the operation arrived through an
   * event bus.
   */
  private String ip;

  private String message;

  /** Exceptions chain, if any. First exception is topmost, and last is a root cause. */
  private ExceptionDescription[] exceptionsChain;

  /** Tenant ID of the consumer application which emitted this event, if configured. */
  private String tenantId;

  private String severity;
  private String thread;
  private String loggerName;
  private String action;
  private String user;
  private String serviceName;
  private String serviceVersion;
  private String nodeIp;
  private String nodeName;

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

  public String getParentSpanId() {
    return parentSpanId;
  }

  public void setParentSpanId(String parentSpanId) {
    this.parentSpanId = parentSpanId;
  }

  public long getTimeStamp() {
    return timeStamp;
  }

  public void setTimeStamp(long timeStamp) {
    this.timeStamp = timeStamp;
  }

  public String getSeverity() {
    return severity;
  }

  public void setSeverity(String severity) {
    this.severity = severity;
  }

  public String getThread() {
    return thread;
  }

  public void setThread(String thread) {
    this.thread = thread;
  }

  public String getLoggerName() {
    return loggerName;
  }

  public void setLoggerName(String loggerName) {
    this.loggerName = loggerName;
  }

  public String getAction() {
    return action;
  }

  public void setAction(String action) {
    this.action = action;
  }

  public String getUser() {
    return user;
  }

  public void setUser(String user) {
    this.user = user;
  }

  public String getIp() {
    return ip;
  }

  public void setIp(String ip) {
    this.ip = ip;
  }

  public String getMessage() {
    return message;
  }

  public void setMessage(String message) {
    this.message = message;
  }

  public ExceptionDescription[] getExceptionsChain() {
    return exceptionsChain;
  }

  public void setExceptionsChain(ExceptionDescription[] exceptionsChain) {
    this.exceptionsChain = exceptionsChain;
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

  public String getNodeIp() {
    return nodeIp;
  }

  public void setNodeIp(String nodeIp) {
    this.nodeIp = nodeIp;
  }

  public String getNodeName() {
    return nodeName;
  }

  public void setNodeName(String nodeName) {
    this.nodeName = nodeName;
  }

  public String getTenantId() {
    return tenantId;
  }

  public void setTenantId(String tenantId) {
    this.tenantId = tenantId;
  }
}
