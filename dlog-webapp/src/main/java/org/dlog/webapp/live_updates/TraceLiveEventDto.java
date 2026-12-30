package org.dlog.webapp.live_updates;

import com.google.gson.JsonObject;

/**
 * Carries one event which the persister stored for a trace to a trace page which watches for it,
 * the way the events endpoint of the trace serves events: an exception which has own code frames
 * carries its filtered stack trace, so that the page renders the event without any logic of its
 * own.
 *
 * <p>The event travels as the JSON of the stored line, enriched. It is a {@link JsonObject} because
 * the WebUI writes its JSON with Gson, which sends the object as it is.
 */
public class TraceLiveEventDto {

  /**
   * Holds the event, with the title and the stack traces of its exceptions formatted the way Java
   * prints a stack trace.
   */
  private JsonObject event;

  /**
   * Holds the id of the row of the exception hash of the event, for the link to the details of the
   * exception; {@code null} when the event carries no exception.
   */
  private Long exceptionId;

  public JsonObject getEvent() {
    return event;
  }

  public void setEvent(JsonObject event) {
    this.event = event;
  }

  public Long getExceptionId() {
    return exceptionId;
  }

  public void setExceptionId(Long exceptionId) {
    this.exceptionId = exceptionId;
  }
}
