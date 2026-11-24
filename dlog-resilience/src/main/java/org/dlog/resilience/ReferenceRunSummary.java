package org.dlog.resilience;

/**
 * Final summary record appended to the reference file when a run finishes.
 *
 * <p>Its delivery counters (dispatched/discarded events, accepted writes, asynchronous write
 * failures) are informational diagnostics only: the generator records them but never evaluates
 * them. It performs no validation of the communication between client and server, and the run never
 * fails because of their values - judging delivery is the separate {@code verify} mode's job.
 */
public class ReferenceRunSummary {
  private String recordType = "summary";
  private String runId;
  private long tracesCompleted;
  private long elapsedMillis;
  private long dispatchedEvents;
  private long discardedEvents;
  private long acceptedWrites;
  private long asynchronousWriteFailures;

  public String getRecordType() {
    return recordType;
  }

  public String getRunId() {
    return runId;
  }

  public void setRunId(String runId) {
    this.runId = runId;
  }

  public long getTracesCompleted() {
    return tracesCompleted;
  }

  public long getDispatchedEvents() {
    return dispatchedEvents;
  }

  public void setDispatchedEvents(long dispatchedEvents) {
    this.dispatchedEvents = dispatchedEvents;
  }

  public long getDiscardedEvents() {
    return discardedEvents;
  }

  public void setDiscardedEvents(long discardedEvents) {
    this.discardedEvents = discardedEvents;
  }

  public void setTracesCompleted(long tracesCompleted) {
    this.tracesCompleted = tracesCompleted;
  }

  public long getElapsedMillis() {
    return elapsedMillis;
  }

  public void setElapsedMillis(long elapsedMillis) {
    this.elapsedMillis = elapsedMillis;
  }

  public long getAcceptedWrites() {
    return acceptedWrites;
  }

  public void setAcceptedWrites(long acceptedWrites) {
    this.acceptedWrites = acceptedWrites;
  }

  public long getAsynchronousWriteFailures() {
    return asynchronousWriteFailures;
  }

  public void setAsynchronousWriteFailures(long asynchronousWriteFailures) {
    this.asynchronousWriteFailures = asynchronousWriteFailures;
  }
}
