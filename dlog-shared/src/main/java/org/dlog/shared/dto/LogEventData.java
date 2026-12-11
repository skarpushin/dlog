package org.dlog.shared.dto;

import java.io.Serializable;

public class LogEventData implements Serializable {
  /**
   * Trace ID is a "Root" ID that is common for all log lines across all services invocations across
   * all boundaries for given operation
   */
  private String traceId;

  /**
   * Span ID is an ID of service boundary, or logical boundary. Whenever request is sent to other
   * service new span ID must be created. But also you can create new Span while processing some
   * operation by same service to depict set of actions which belong to certain Domain Object or
   * processing Step. For root Span, its ID will match TraceID
   */
  private String spanId;

  /** ID of a parent span which spawned this span. For root Span, this field will be null. */
  private String parentSpanId;

  /** Millis from epoch int UTC-0 */
  private long timeStamp;

  /** IP from which request came. When operation came from event bus, this might be null */
  private String ip;

  /** Log message */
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
