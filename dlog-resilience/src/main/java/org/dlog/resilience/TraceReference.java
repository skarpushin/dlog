package org.dlog.resilience;

/**
 * Reference metrics of one generated trace.
 *
 * <p>The values describe exactly what was sent to the slf4j API for this trace - they are computed
 * at the logging call sites, not on the delivery side. One instance is written to the reference
 * file for every fully generated trace, and the verification mode later compares them against the
 * trace data returned by DLog to prove that everything sent to slf4j reached the server.
 */
public class TraceReference {
  private String recordType = "trace";
  private String traceId;
  private long eventCount;
  private long lineCount;
  private long totalMessagesLength;
  private String messagesHash;

  public TraceReference() {}

  public TraceReference(
      String traceId,
      long eventCount,
      long lineCount,
      long totalMessagesLength,
      String messagesHash) {
    this.traceId = traceId;
    this.eventCount = eventCount;
    this.lineCount = lineCount;
    this.totalMessagesLength = totalMessagesLength;
    this.messagesHash = messagesHash;
  }

  public String getRecordType() {
    return recordType;
  }

  public String getTraceId() {
    return traceId;
  }

  public long getEventCount() {
    return eventCount;
  }

  public long getLineCount() {
    return lineCount;
  }

  public long getTotalMessagesLength() {
    return totalMessagesLength;
  }

  public String getMessagesHash() {
    return messagesHash;
  }
}
