package org.dlog.client.code.dto;

/**
 * A DTO that is used to carry DLog information when Operation is initiated (REST api call, ESB
 * event, Background worker, etc...)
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
