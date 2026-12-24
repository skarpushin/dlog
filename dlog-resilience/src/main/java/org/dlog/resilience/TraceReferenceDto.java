package org.dlog.resilience;

/**
 * Represents the reference metrics of one generated trace.
 *
 * <p>The values describe exactly what was sent to the slf4j API for this trace; the logging call
 * sites compute them, not the delivery side. One instance is written to the reference file per
 * trace; see {@link ReferenceFileWriter}.
 */
public class TraceReferenceDto {
  private String recordType = "trace";
  private String traceId;
  private long eventCount;
  private long lineCount;
  private long totalMessagesLength;
  private String messagesHash;

  public String getRecordType() {
    return recordType;
  }

  public void setRecordType(String recordType) {
    this.recordType = recordType;
  }

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public long getEventCount() {
    return eventCount;
  }

  public void setEventCount(long eventCount) {
    this.eventCount = eventCount;
  }

  public long getLineCount() {
    return lineCount;
  }

  public void setLineCount(long lineCount) {
    this.lineCount = lineCount;
  }

  public long getTotalMessagesLength() {
    return totalMessagesLength;
  }

  public void setTotalMessagesLength(long totalMessagesLength) {
    this.totalMessagesLength = totalMessagesLength;
  }

  public String getMessagesHash() {
    return messagesHash;
  }

  public void setMessagesHash(String messagesHash) {
    this.messagesHash = messagesHash;
  }

  /** Assembles a {@link TraceReferenceDto}; every property which is not set stays {@code null}. */
  public static class Builder {
    private final TraceReferenceDto reference = new TraceReferenceDto();

    public Builder traceId(String traceId) {
      reference.setTraceId(traceId);
      return this;
    }

    public Builder eventCount(long eventCount) {
      reference.setEventCount(eventCount);
      return this;
    }

    public Builder lineCount(long lineCount) {
      reference.setLineCount(lineCount);
      return this;
    }

    public Builder totalMessagesLength(long totalMessagesLength) {
      reference.setTotalMessagesLength(totalMessagesLength);
      return this;
    }

    public Builder messagesHash(String messagesHash) {
      reference.setMessagesHash(messagesHash);
      return this;
    }

    /**
     * @return the assembled reference
     */
    public TraceReferenceDto build() {
      return reference;
    }
  }
}
