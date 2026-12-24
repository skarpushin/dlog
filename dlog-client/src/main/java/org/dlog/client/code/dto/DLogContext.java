package org.dlog.client.code.dto;

public class DLogContext {

  /** Log correlation ID */
  private String traceId;

  /** Span ID that initiated this call */
  private String parentSpanId;

  /** Span ID of this context */
  private String spanId;

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public String getParentSpanId() {
    return parentSpanId;
  }

  public void setParentSpanId(String parentSpanId) {
    this.parentSpanId = parentSpanId;
  }

  public String getSpanId() {
    return spanId;
  }

  public void setSpanId(String spanId) {
    this.spanId = spanId;
  }
}
