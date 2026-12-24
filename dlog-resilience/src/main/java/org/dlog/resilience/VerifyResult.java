package org.dlog.resilience;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Represents the outcome of a verification run and holds the counters of every mismatch category,
 * up to ten sample trace ids per category and the reason of a run that could not be performed at
 * all.
 *
 * <p>Category counters are independent, so a trace with a dropped event increments the
 * events-count, messages-length and messages-hash counters at once. Trace ids are never verified in
 * bulk because the {@code missing} category covers the reference traces that the server does not
 * know about.
 */
public class VerifyResult {
  /**
   * Category of a problem found by the verification run. The label is how the summary names the
   * category.
   */
  public enum Mismatch {
    MISSING("missing traces"),
    EVENTS_COUNT("mismatched events count"),
    MESSAGES_LENGTH("mismatched messages length"),
    MESSAGES_HASH("mismatched messages hash"),
    FETCH_ERRORS("fetch errors");

    private final String label;

    Mismatch(String label) {
      this.label = label;
    }

    /**
     * @return the human-readable name of the category, as the summary prints it
     */
    public String getLabel() {
      return label;
    }
  }

  private long totalTraces;
  private long tracesChecked;
  private long missingTraces;
  private long eventCountMismatches;
  private long messagesLengthMismatches;
  private long messagesHashMismatches;
  private long fetchErrors;
  private long malformedReferenceLines;

  /** Holds the samples per category; it is empty when no category has samples. */
  private Map<Mismatch, List<String>> samples = new EnumMap<>(Mismatch.class);

  /** Holds the reason the run failed before completion; {@code null} when the run completed. */
  private String failureReason;

  /**
   * Tells whether the run completed, checked every reference trace and found no missing or
   * mismatched trace. Malformed reference lines are only a warning.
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

  public void setTotalTraces(long totalTraces) {
    this.totalTraces = totalTraces;
  }

  public long getTracesChecked() {
    return tracesChecked;
  }

  public void setTracesChecked(long tracesChecked) {
    this.tracesChecked = tracesChecked;
  }

  public long getMissingTraces() {
    return missingTraces;
  }

  public void setMissingTraces(long missingTraces) {
    this.missingTraces = missingTraces;
  }

  public long getEventCountMismatches() {
    return eventCountMismatches;
  }

  public void setEventCountMismatches(long eventCountMismatches) {
    this.eventCountMismatches = eventCountMismatches;
  }

  public long getMessagesLengthMismatches() {
    return messagesLengthMismatches;
  }

  public void setMessagesLengthMismatches(long messagesLengthMismatches) {
    this.messagesLengthMismatches = messagesLengthMismatches;
  }

  public long getMessagesHashMismatches() {
    return messagesHashMismatches;
  }

  public void setMessagesHashMismatches(long messagesHashMismatches) {
    this.messagesHashMismatches = messagesHashMismatches;
  }

  public long getFetchErrors() {
    return fetchErrors;
  }

  public void setFetchErrors(long fetchErrors) {
    this.fetchErrors = fetchErrors;
  }

  public long getMalformedReferenceLines() {
    return malformedReferenceLines;
  }

  public void setMalformedReferenceLines(long malformedReferenceLines) {
    this.malformedReferenceLines = malformedReferenceLines;
  }

  /**
   * @return up to ten sample trace ids (or error details) per non-empty category, keyed by the
   *     {@link Mismatch} category; the map is empty when no category has samples
   */
  public Map<Mismatch, List<String>> getSamples() {
    return samples;
  }

  public void setSamples(Map<Mismatch, List<String>> samples) {
    this.samples = samples;
  }

  /**
   * @return the reason the run failed before completion, or {@code null} on completed runs
   */
  public String getFailureReason() {
    return failureReason;
  }

  public void setFailureReason(String failureReason) {
    this.failureReason = failureReason;
  }

  /**
   * @return the percentage of missing traces among all reference traces, formatted with one decimal
   *     place
   */
  public String missingPercentage() {
    if (totalTraces == 0) {
      return "0.0";
    }
    return String.format("%.1f", 100.0d * missingTraces / totalTraces);
  }

  /**
   * Assembles a {@link VerifyResult}. Every counter is {@code 0}, the samples are empty and the
   * failure reason is {@code null} unless the builder sets them.
   */
  public static class Builder {
    private final VerifyResult result = new VerifyResult();

    public Builder totalTraces(long totalTraces) {
      result.setTotalTraces(totalTraces);
      return this;
    }

    public Builder tracesChecked(long tracesChecked) {
      result.setTracesChecked(tracesChecked);
      return this;
    }

    public Builder missingTraces(long missingTraces) {
      result.setMissingTraces(missingTraces);
      return this;
    }

    public Builder eventCountMismatches(long eventCountMismatches) {
      result.setEventCountMismatches(eventCountMismatches);
      return this;
    }

    public Builder messagesLengthMismatches(long messagesLengthMismatches) {
      result.setMessagesLengthMismatches(messagesLengthMismatches);
      return this;
    }

    public Builder messagesHashMismatches(long messagesHashMismatches) {
      result.setMessagesHashMismatches(messagesHashMismatches);
      return this;
    }

    public Builder fetchErrors(long fetchErrors) {
      result.setFetchErrors(fetchErrors);
      return this;
    }

    public Builder malformedReferenceLines(long malformedReferenceLines) {
      result.setMalformedReferenceLines(malformedReferenceLines);
      return this;
    }

    public Builder samples(Map<Mismatch, List<String>> samples) {
      result.setSamples(samples);
      return this;
    }

    public Builder failureReason(String failureReason) {
      result.setFailureReason(failureReason);
      return this;
    }

    /**
     * @return the assembled outcome
     */
    public VerifyResult build() {
      return result;
    }
  }
}
