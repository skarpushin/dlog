package org.dlog.client.code.dto;

/**
 * Carries DLog context information into an operation that a service initiates, such as a REST call
 * or an event.
 */
public class DLogInputParameters {

  /** Log correlation ID */
  private String traceId;

  /** Span ID that initiated this call */
  private String parentSpanId;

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
}
