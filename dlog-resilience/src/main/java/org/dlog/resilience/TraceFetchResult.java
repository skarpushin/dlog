package org.dlog.resilience;

import java.util.Objects;

/**
 * Outcome of fetching one trace's events from DLog Web UI.
 *
 * <ul>
 *   <li>{@link Status#FOUND} - the trace exists and its events were delivered to the consumer
 *   <li>{@link Status#NOT_FOUND} - the server has no stored events for the trace id
 *   <li>{@link Status#ERROR} - the fetch failed (network, unexpected HTTP status, malformed data)
 * </ul>
 */
public class TraceFetchResult {
  /** Why the fetch ended the way it did. */
  public enum Status {
    FOUND,
    NOT_FOUND,
    ERROR
  }

  private final Status status;
  private final String errorMessage;

  private TraceFetchResult(Status status, String errorMessage) {
    this.status = status;
    this.errorMessage = errorMessage;
  }

  public static TraceFetchResult found() {
    return new TraceFetchResult(Status.FOUND, null);
  }

  public static TraceFetchResult notFound() {
    return new TraceFetchResult(Status.NOT_FOUND, null);
  }

  public static TraceFetchResult error(String errorMessage) {
    return new TraceFetchResult(Status.ERROR, errorMessage);
  }

  public Status getStatus() {
    return status;
  }

  /** Detail for {@link Status#ERROR} results; {@code null} otherwise. */
  public String getErrorMessage() {
    return errorMessage;
  }

  @Override
  public String toString() {
    return status == Status.ERROR ? "ERROR (" + errorMessage + ")" : status.toString();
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
}
