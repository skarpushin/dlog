package org.dlog.resilience;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Outcome of a verification run: counters of every mismatch category, up to ten sample trace ids
 * per category, and a failure reason when the run could not be performed at all.
 *
 * <p>Category counters are independent: a trace with a dropped event increments the events-count,
 * messages-length and messages-hash counters at once. Trace ids are never verified in bulk - the
 * {@code missing} category covers reference traces that the server knows nothing about.
 */
public class VerifyResult {
  /** Sample list keys, also used as summary labels. */
  public static final String SAMPLE_MISSING = "missing traces";

  public static final String SAMPLE_EVENTS_COUNT = "mismatched events count";
  public static final String SAMPLE_MESSAGES_LENGTH = "mismatched messages length";
  public static final String SAMPLE_MESSAGES_HASH = "mismatched messages hash";
  public static final String SAMPLE_FETCH_ERRORS = "fetch errors";

  private final long totalTraces;
  private final long tracesChecked;
  private final long missingTraces;
  private final long eventCountMismatches;
  private final long messagesLengthMismatches;
  private final long messagesHashMismatches;
  private final long fetchErrors;
  private final long malformedReferenceLines;
  private final Map<String, List<String>> samples;
  private final String failureReason;

  VerifyResult(
      long totalTraces,
      long tracesChecked,
      long missingTraces,
      long eventCountMismatches,
      long messagesLengthMismatches,
      long messagesHashMismatches,
      long fetchErrors,
      long malformedReferenceLines,
      Map<String, List<String>> samples,
      String failureReason) {
    this.totalTraces = totalTraces;
    this.tracesChecked = tracesChecked;
    this.missingTraces = missingTraces;
    this.eventCountMismatches = eventCountMismatches;
    this.messagesLengthMismatches = messagesLengthMismatches;
    this.messagesHashMismatches = messagesHashMismatches;
    this.fetchErrors = fetchErrors;
    this.malformedReferenceLines = malformedReferenceLines;
    this.samples = samples;
    this.failureReason = failureReason;
  }

  /** Result for a run that failed before any verification happened. */
  public static VerifyResult failed(long malformedReferenceLines, String failureReason) {
    return new VerifyResult(
        0, 0, 0, 0, 0, 0, 0, malformedReferenceLines, Collections.emptyMap(), failureReason);
  }

  /**
   * {@code true} when the run completed, every reference trace was checked, and no trace is missing
   * or mismatched. Malformed reference lines are only a warning.
   */
  public boolean isSuccess() {
    return failureReason == null
        && missingTraces == 0
        && eventCountMismatches == 0
        && messagesLengthMismatches == 0
        && messagesHashMismatches == 0
        && fetchErrors == 0;
  }

  public long getTotalTraces() {
    return totalTraces;
  }

  public long getTracesChecked() {
    return tracesChecked;
  }

  public long getMissingTraces() {
    return missingTraces;
  }

  public long getEventCountMismatches() {
    return eventCountMismatches;
  }

  public long getMessagesLengthMismatches() {
    return messagesLengthMismatches;
  }

  public long getMessagesHashMismatches() {
    return messagesHashMismatches;
  }

  public long getFetchErrors() {
    return fetchErrors;
  }

  public long getMalformedReferenceLines() {
    return malformedReferenceLines;
  }

  /** Up to ten sample trace ids (or error details) per non-empty category. */
  public Map<String, List<String>> getSamples() {
    return samples;
  }

  /** Reason the run failed before completion; {@code null} on completed runs. */
  public String getFailureReason() {
    return failureReason;
  }

  /** Percentage of missing traces among all reference traces, one decimal place. */
  public String missingPercentage() {
    if (totalTraces == 0) {
      return "0.0";
    }
    return String.format("%.1f", 100.0d * missingTraces / totalTraces);
  }
}
