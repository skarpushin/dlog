package org.dlog.webapp.live_updates.impl;

import java.util.List;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.PersistedEvent;

/**
 * What the persister reported to a page in one call: either the events whose lines it stored, or
 * the span rows it wrote. A page collects the batches until its next update and handles them
 * together.
 */
final class ChangeBatch {

  private final List<PersistedEvent> events;
  private final List<SpanRow> spanRows;

  private ChangeBatch(List<PersistedEvent> events, List<SpanRow> spanRows) {
    this.events = events;
    this.spanRows = spanRows;
  }

  /** Returns the batch of the events whose lines the persister stored. */
  static ChangeBatch ofEvents(List<PersistedEvent> events) {
    return new ChangeBatch(events, List.of());
  }

  /** Returns the batch of the span rows which the persister wrote. */
  static ChangeBatch ofRows(List<SpanRow> spanRows) {
    return new ChangeBatch(List.of(), spanRows);
  }

  /** Returns the stored events of the batch; the list is empty for a batch of span rows. */
  List<PersistedEvent> getEvents() {
    return events;
  }

  /** Returns the written span rows of the batch; the list is empty for a batch of events. */
  List<SpanRow> getSpanRows() {
    return spanRows;
  }

  /** Hands the batch over to the watch the way the persister reported it. */
  void handOverTo(PageWatch watch) {
    if (spanRows.isEmpty()) {
      watch.eventsStored(events);
    } else {
      watch.spanRowsWritten(spanRows);
    }
  }

  /** Returns how many changes the batch holds. */
  int size() {
    return events.size() + spanRows.size();
  }
}
