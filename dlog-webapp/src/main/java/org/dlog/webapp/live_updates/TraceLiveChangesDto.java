package org.dlog.webapp.live_updates;

import java.util.List;
import java.util.Map;

/**
 * Carries to a trace page what changed in the trace since its last update. The first event of the
 * stream brings the page up to date: it carries every span of the trace and the events which were
 * stored after the ones the page holds. Every later event carries the spans which were added or
 * changed and the events which were stored since the last one.
 */
public class TraceLiveChangesDto {

  /**
   * Holds the spans of the trace which the page did not know yet, and those whose row changed, with
   * the values they hold now.
   */
  private List<TraceLiveSpanDto> spans;

  /**
   * Holds the events which the trace stored since the last update, in the order they were stored.
   */
  private List<TraceLiveEventDto> events;

  /**
   * Holds, by span id, the id of the row of the exception hash of the newest exception of the span,
   * for the links to the details of the exceptions. The event which brings the page up to date
   * carries it for every span of the trace; a later event carries an empty map, because each of its
   * events names the exception of its own.
   */
  private Map<String, Long> exceptionIdsBySpanId;

  public List<TraceLiveSpanDto> getSpans() {
    return spans;
  }

  public void setSpans(List<TraceLiveSpanDto> spans) {
    this.spans = spans;
  }

  public List<TraceLiveEventDto> getEvents() {
    return events;
  }

  public void setEvents(List<TraceLiveEventDto> events) {
    this.events = events;
  }

  public Map<String, Long> getExceptionIdsBySpanId() {
    return exceptionIdsBySpanId;
  }

  public void setExceptionIdsBySpanId(Map<String, Long> exceptionIdsBySpanId) {
    this.exceptionIdsBySpanId = exceptionIdsBySpanId;
  }
}
