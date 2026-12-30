package org.dlog.webapp.logs_persister;

import org.dlog.shared.dto.LogEventData;

/** Describes one log event whose line the persister stored, for a {@link LogsPersistListener}. */
public class PersistedEvent {

  /** Holds the stored event, with the values the persister trimmed its long text fields to. */
  private LogEventData event;

  /**
   * Holds the id of the row of the exception hash of the event, which the exception instances of
   * the event refer to; {@code null} when the event carries no exception.
   */
  private Long exceptionId;

  public LogEventData getEvent() {
    return event;
  }

  public void setEvent(LogEventData event) {
    this.event = event;
  }

  public Long getExceptionId() {
    return exceptionId;
  }

  public void setExceptionId(Long exceptionId) {
    this.exceptionId = exceptionId;
  }
}
