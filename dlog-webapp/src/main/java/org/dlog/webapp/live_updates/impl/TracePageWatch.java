package org.dlog.webapp.live_updates.impl;

import com.google.common.base.Preconditions;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.live_updates.TraceLiveChangesDto;
import org.dlog.webapp.live_updates.TraceLiveEventDto;
import org.dlog.webapp.live_updates.TraceLiveRequest;
import org.dlog.webapp.live_updates.TraceLiveSpanDto;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.PersistedEvent;
import org.dlog.webapp.logs_persister.TraceEventsEnricher;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.summerb.easycrud.query.OrderBy;

/**
 * One trace page which watches for the events and spans which the trace stores while it is shown,
 * see {@link org.dlog.webapp.live_updates.LiveUpdatesRegistry#openTraceStream}. Its first event
 * brings the page up to date: every span of the trace, and the events which were stored after the
 * ones the page holds, which are read from the storage. Every later event carries what the
 * persister reported since.
 *
 * <p>The page watches from the moment its stream opens, and its first event is prepared after that,
 * so the storage can hold events which the persister reported already. The event of an identical
 * stored line is told apart by its line: what was read from the storage goes out, and the report of
 * the same event is dropped.
 */
final class TracePageWatch extends PageWatch {

  private static final String CHANGES_EVENT = "changes";

  private final SpanRowService spanRowService;
  private final ExceptionInstanceRowService exceptionInstanceRowService;
  private final LogLinesIoService logLinesIoService;
  private final TraceEventsEnricher traceEventsEnricher;
  private final Gson gson;
  private final TraceLiveRequest page;
  private final OrderBy orderByStartedAt;

  /**
   * Holds every span of the trace the page was told about, by id, which decides what it selects.
   */
  private final Map<String, SpanRow> spansById = new HashMap<>();

  /**
   * Holds how many events of the trace went out. It is the id of the last event of the stream: a
   * browser which connects again names it, and the new stream continues behind it.
   */
  private int eventsSent;

  TracePageWatch(
      SpanRowService spanRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      LogLinesIoService logLinesIoService,
      TraceEventsEnricher traceEventsEnricher,
      Gson gson,
      ScheduledExecutorService executor,
      long batchIntervalMillis,
      TraceLiveRequest page,
      WatchRegistry watchRegistry) {
    super(executor, batchIntervalMillis, watchRegistry);
    Preconditions.checkArgument(spanRowService != null, "spanRowService must not be null");
    Preconditions.checkArgument(
        exceptionInstanceRowService != null, "exceptionInstanceRowService must not be null");
    Preconditions.checkArgument(logLinesIoService != null, "logLinesIoService must not be null");
    Preconditions.checkArgument(
        traceEventsEnricher != null, "traceEventsEnricher must not be null");
    Preconditions.checkArgument(gson != null, "gson must not be null");
    Preconditions.checkArgument(page != null, "page must not be null");
    this.spanRowService = spanRowService;
    this.exceptionInstanceRowService = exceptionInstanceRowService;
    this.logLinesIoService = logLinesIoService;
    this.traceEventsEnricher = traceEventsEnricher;
    this.gson = gson;
    this.page = page;
    this.orderByStartedAt = spanRowService.orderBy(SpanRow::getStartedAt).asc();
  }

  /** Collects the stored events of the trace; the events of other traces are left alone. */
  @Override
  void eventsStored(List<PersistedEvent> events) {
    List<PersistedEvent> eventsOfTrace = new ArrayList<>();
    for (PersistedEvent event : events) {
      if (page.getTraceId().equals(event.getEvent().getTraceId())) {
        eventsOfTrace.add(event);
      }
    }
    if (!eventsOfTrace.isEmpty()) {
      super.eventsStored(eventsOfTrace);
    }
  }

  /** Collects the written span rows of the trace; the rows of other traces are left alone. */
  @Override
  void spanRowsWritten(List<SpanRow> spanRows) {
    List<SpanRow> rowsOfTrace = new ArrayList<>();
    for (SpanRow spanRow : spanRows) {
      if (page.getTraceId().equals(spanRow.getTraceId())) {
        rowsOfTrace.add(spanRow);
      }
    }
    if (!rowsOfTrace.isEmpty()) {
      super.spanRowsWritten(rowsOfTrace);
    }
  }

  /**
   * Brings the page up to date: every span of the trace, the events which were stored after the
   * ones the page holds, and the exception of each span for the links to its details.
   */
  @Override
  void sendPageState() {
    // The lines stored before the page watched: everything behind the events the page holds. The
    // storage is read before the reports of the persister are taken, so that every event it covers
    // is in either the lines or the reports
    List<String> storedLines = new ArrayList<>();
    long[] lineIndex = {0};
    logLinesIoService.pumpJson(
        page.getTraceId(),
        line -> {
          if (lineIndex[0]++ >= page.getKnownEventCount()) {
            storedLines.add(line);
          }
          return true;
        });
    List<ChangeBatch> batches = takePendingBatches();

    TraceLiveChangesDto changes = new TraceLiveChangesDto();
    changes.setEvents(new ArrayList<>());
    Map<String, Integer> readLineCounts = new HashMap<>();
    for (String storedLine : storedLines) {
      readLineCounts.merge(storedLine, 1, Integer::sum);
      changes.getEvents().add(eventDtoOf(storedLine, null));
    }
    for (ChangeBatch batch : batches) {
      for (PersistedEvent event : batch.getEvents()) {
        String line = gson.toJson(event.getEvent());
        if (readLineCounts.getOrDefault(line, 0) > 0) {
          readLineCounts.computeIfPresent(line, (readLine, count) -> count > 1 ? count - 1 : null);
        } else {
          changes.getEvents().add(eventDtoOf(line, event.getExceptionId()));
        }
      }
    }
    // The spans are read after the reports were taken, so that they include the rows the reports
    // named
    changes.setSpans(spanDtosOf(findSpansOfTrace()));
    changes.setExceptionIdsBySpanId(
        exceptionInstanceRowService.findNewestExceptionIdsBySpanId(page.getTraceId()));

    eventsSent = (int) (page.getKnownEventCount() + changes.getEvents().size());
    sendChanges(changes);
  }

  /**
   * Sends the spans of the trace which were added or changed, and its events which were stored,
   * since the last update.
   */
  @Override
  protected void sendUpdate(List<ChangeBatch> batches) {
    Map<String, SpanRow> changedRowsById = new HashMap<>();
    List<PersistedEvent> events = new ArrayList<>();
    for (ChangeBatch batch : batches) {
      for (SpanRow spanRow : batch.getSpanRows()) {
        changedRowsById.put(spanRow.getId(), spanRow);
      }
      events.addAll(batch.getEvents());
    }
    TraceLiveChangesDto changes = new TraceLiveChangesDto();
    changes.setSpans(spanDtosOf(new ArrayList<>(changedRowsById.values())));
    changes.setEvents(new ArrayList<>());
    for (PersistedEvent event : events) {
      changes.getEvents().add(eventDtoOf(gson.toJson(event.getEvent()), event.getExceptionId()));
    }
    changes.setExceptionIdsBySpanId(Map.of());
    eventsSent += events.size();
    sendChanges(changes);
  }

  /** Returns the spans of the trace ordered by their start time, the way the page loads them. */
  private List<SpanRow> findSpansOfTrace() {
    return spanRowService
        .query()
        .eq(SpanRow::getTraceId, page.getTraceId())
        .findAll(orderByStartedAt);
  }

  /**
   * Returns the spans with whether the page shows the events of each, which is what the page
   * selects when it loads: every span of a page about a whole trace; of a page about one span, that
   * span and the spans nested in it when the page includes them.
   */
  private List<TraceLiveSpanDto> spanDtosOf(List<SpanRow> spanRows) {
    for (SpanRow spanRow : spanRows) {
      spansById.put(spanRow.getId(), spanRow);
    }
    List<TraceLiveSpanDto> ret = new ArrayList<>(spanRows.size());
    for (SpanRow spanRow : spanRows) {
      TraceLiveSpanDto dto = new TraceLiveSpanDto();
      dto.setSpan(spanRow);
      dto.setSelected(isSelectedOnPage(spanRow));
      ret.add(dto);
    }
    return ret;
  }

  /**
   * Tells whether the page shows the events of the span by walking up from the span to the span the
   * page is about. A span whose parent the page was not told about counts as a root.
   */
  private boolean isSelectedOnPage(SpanRow span) {
    if (page.getFocusSpanId() == null) {
      return true;
    }
    SpanRow current = span;
    while (current != null) {
      if (page.getFocusSpanId().equals(current.getId())) {
        return true;
      }
      if (!page.isRecursive()) {
        return false;
      }
      current = spansById.get(current.getParentSpanId());
    }
    return false;
  }

  /**
   * Returns the event of the stored line the way the events endpoint of the trace serves it.
   *
   * @param storedLine the line of the event, exactly as the storage stores it
   * @param exceptionId the id of the row of the exception hash of the event; {@code null} when the
   *     events endpoint would have to be asked for it
   * @throws com.google.gson.JsonSyntaxException when the enriched line is not the JSON of an event
   */
  private TraceLiveEventDto eventDtoOf(String storedLine, Long exceptionId) {
    JsonObject event =
        JsonParser.parseString(traceEventsEnricher.enrich(storedLine)).getAsJsonObject();
    TraceLiveEventDto ret = new TraceLiveEventDto();
    ret.setEvent(event);
    ret.setExceptionId(exceptionId);
    return ret;
  }

  /** Sends the changes as the next event of the stream, which counts the events which went out. */
  private void sendChanges(TraceLiveChangesDto changes) {
    sendEvent(
        SseEmitter.event()
            .name(CHANGES_EVENT)
            .id(String.valueOf(eventsSent))
            .data(changes, MediaType.APPLICATION_JSON));
  }
}
