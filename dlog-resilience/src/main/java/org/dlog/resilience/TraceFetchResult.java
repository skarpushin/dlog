package org.dlog.resilience;

import java.util.Objects;

/**
 * Represents the outcome of fetching the events of one trace from the DLog Web UI.
 *
 * <ul>
 *   <li>{@link Status#FOUND} means the trace exists and the consumer receives its events
 *   <li>{@link Status#NOT_FOUND} means the server has no stored events for the trace id
 *   <li>{@link Status#ERROR} means the fetch failed (network, unexpected HTTP status, malformed
 *       data)
 * </ul>
 */
public class TraceFetchResult {
  /** Indicates why the fetch ended the way it did. */
  public enum Status {
    FOUND,
    NOT_FOUND,
    ERROR
  }

  private Status status;

  /** Holds the detail message of an {@link Status#ERROR} result; {@code null} otherwise. */
  private String errorMessage;

  public Status getStatus() {
    return status;
  }

  public void setStatus(Status status) {
    this.status = status;
  }

  /**
   * @return the detail message for {@link Status#ERROR} results, or {@code null} otherwise
   */
  public String getErrorMessage() {
    return errorMessage;
  }

  public void setErrorMessage(String errorMessage) {
    this.errorMessage = errorMessage;
  }

  @Override
  public String toString() {
    return status == Status.ERROR ? "ERROR (" + errorMessage + ")" : String.valueOf(status);
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof TraceFetchResult)) {
      return false;
    }
    TraceFetchResult that = (TraceFetchResult) o;
    return status == that.status && Objects.equals(errorMessage, that.errorMessage);
  }

  @Override
  public int hashCode() {
    return Objects.hash(status, errorMessage);
  }

  /** Assembles a {@link TraceFetchResult}; every property which is not set stays {@code null}. */
  public static class Builder {
    private final TraceFetchResult result = new TraceFetchResult();

    public Builder status(Status status) {
      result.setStatus(status);
      return this;
    }

    public Builder errorMessage(String errorMessage) {
      result.setErrorMessage(errorMessage);
      return this;
    }

    /**
     * @return the assembled outcome
     */
    public TraceFetchResult build() {
      return result;
    }
  }
}
