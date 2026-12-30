package org.dlog.webapp.live_updates.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Function;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.live_updates.TraceLiveChangesDto;
import org.dlog.webapp.live_updates.TraceLiveRequest;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.PersistedEvent;
import org.dlog.webapp.logs_persister.TraceEventsEnricher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter.DataWithMediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter.SseEventBuilder;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.easycrud.query.OrderByBuilder;
import org.summerb.easycrud.query.Query;

/**
 * Checks the stream of a trace page where the storage and the reports of the persister meet: the
 * first event of the stream brings the page up to date from the storage while the persister reports
 * what it stores, and an event which both deliver goes out once.
 */
class TracePageWatchTest {

  private final SpanRowService spanRowService = mock(SpanRowService.class);
  private final ExceptionInstanceRowService exceptionInstanceRowService =
      mock(ExceptionInstanceRowService.class);
  private final LogLinesIoService logLinesIoService = mock(LogLinesIoService.class);
  private final ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
  private final Gson gson = new Gson();

  /** The watches which told the registry that their stream ended; none is expected in a test. */
  private final List<PageWatch> forgotten = new ArrayList<>();

  private final WatchRegistry watchRegistry = forgotten::add;

  /** What the persister reports the moment a line is read, as it can while the page reads. */
  private final List<ChangeBatch> reportsDuringTheRead = new ArrayList<>();

  /** The watch under test; what is reported while it reads goes to it. */
  private TracePageWatch watchUnderTest;

  @BeforeEach
  void traceOfOneSpan() {
    @SuppressWarnings("unchecked")
    OrderByBuilder<SpanRow> orderByBuilder = mock(OrderByBuilder.class);
    when(orderByBuilder.asc()).thenReturn(OrderBy.Asc("startedAt"));
    when(spanRowService.orderBy(any())).thenReturn(orderByBuilder);
    @SuppressWarnings("unchecked")
    Query<String, SpanRow> query = mock(Query.class, RETURNS_SELF);
    when(spanRowService.query()).thenReturn(query);
    SpanRow span = new SpanRow();
    span.setId("s1");
    span.setTraceId("t1");
    when(query.findAll(any(OrderBy.class))).thenReturn(List.of(span));
    when(exceptionInstanceRowService.findNewestExceptionIdsBySpanId("t1")).thenReturn(Map.of());
    doAnswer(
            invocation -> {
              Function<String, Boolean> consumer = invocation.getArgument(1);
              consumer.apply(gson.toJson(event("first message")));
              consumer.apply(gson.toJson(event("second message")));
              reportsDuringTheRead.forEach(report -> report.handOverTo(watchUnderTest));
              return null;
            })
        .when(logLinesIoService)
        .pumpJson(eq("t1"), any());
  }

  /**
   * The persister may report an event while the page reads the storage to bring itself up to date.
   * The read delivers that event already, so its report is dropped and the event goes out once. The
   * id of the event of the stream counts the events of the trace which went out.
   */
  @Test
  void catchUpDropsAnEventWhichThePersisterReportedWhileTheStorageWasRead() {
    // GIVEN: a page which holds the first of the two stored events of its trace, and a persister
    // which reports the second one while the page reads
    TracePageWatch watch = spy(watchHolding(1));
    List<SseEventBuilder> sent = interceptEventsOf(watch);
    reportsDuringTheRead.add(
        ChangeBatch.ofEvents(List.of(persisted(event("second message"), null))));

    // WHEN: the stream of the page opens
    watch.start(new SseEmitter(0L));

    // THEN: its first event carries the second event once, and the span of the trace
    TraceLiveChangesDto changes = changesOf(sent);
    assertEquals(List.of("second message"), messagesOf(changes));
    assertEquals(1, changes.getSpans().size(), changes.getSpans().toString());
    assertEquals("s1", changes.getSpans().get(0).getSpan().getId());
    assertTrue(changes.getSpans().get(0).isSelected());
    // ... and its id counts the events of the trace which went out
    assertTrue(frameOf(sent).startsWith("event:changes\nid:2\ndata:"), frameOf(sent));
    // ... and nothing is left to send later
    assertEquals(List.of(), watch.takePendingBatches());
  }

  /**
   * An event which the persister reports while the page reads, and which the read does not deliver
   * because it was stored behind the lines the page holds, goes out: the read and the reports
   * together leave no gap.
   */
  @Test
  void catchUpSendsAnEventWhichTheReadDidNotDeliver() {
    // GIVEN: a page which holds both stored events of its trace, and a persister which reports an
    // event while the page reads
    TracePageWatch watch = spy(watchHolding(2));
    List<SseEventBuilder> sent = interceptEventsOf(watch);
    reportsDuringTheRead.add(ChangeBatch.ofEvents(List.of(persisted(event("third message"), 7L))));

    // WHEN: the stream of the page opens
    watch.start(new SseEmitter(0L));

    // THEN: its first event carries that event, with the id of its exception, and its id counts
    // the events which went out
    TraceLiveChangesDto changes = changesOf(sent);
    assertEquals(List.of("third message"), messagesOf(changes));
    assertEquals(Long.valueOf(7L), changes.getEvents().get(0).getExceptionId());
    assertTrue(frameOf(sent).startsWith("event:changes\nid:3\ndata:"), frameOf(sent));
  }

  /** Returns a watch of the page about the trace, which holds the given number of its events. */
  private TracePageWatch watchHolding(int knownEventCount) {
    TraceLiveRequest page = new TraceLiveRequest();
    page.setTraceId("t1");
    page.setKnownEventCount(knownEventCount);
    TraceEventsEnricher traceEventsEnricher = storedLine -> storedLine;
    return new TracePageWatch(
        spanRowService,
        exceptionInstanceRowService,
        logLinesIoService,
        traceEventsEnricher,
        gson,
        executor,
        0,
        page,
        watchRegistry);
  }

  /** Makes the watch hand its events to the list instead of the browser, and returns the list. */
  private List<SseEventBuilder> interceptEventsOf(TracePageWatch watch) {
    watchUnderTest = watch;
    List<SseEventBuilder> sent = new ArrayList<>();
    doAnswer(
            invocation -> {
              sent.add(invocation.getArgument(0));
              return null;
            })
        .when(watch)
        .sendEvent(any());
    return sent;
  }

  /** Returns the changes which the first event of the stream carries. */
  private static TraceLiveChangesDto changesOf(List<SseEventBuilder> sent) {
    for (DataWithMediaType item : itemsOf(sent)) {
      if (item.getData() instanceof TraceLiveChangesDto changes) {
        return changes;
      }
    }
    throw new AssertionError("the event must carry the changes: " + frameOf(sent));
  }

  /** Returns the text which frames the first event of the stream: its name, its id and its data. */
  private static String frameOf(List<SseEventBuilder> sent) {
    StringBuilder ret = new StringBuilder();
    for (DataWithMediaType item : itemsOf(sent)) {
      if (item.getData() instanceof String piece) {
        ret.append(piece);
      }
    }
    return ret.toString();
  }

  /** Returns what the first event of the stream consists of. */
  private static Set<DataWithMediaType> itemsOf(List<SseEventBuilder> sent) {
    assertEquals(1, sent.size(), "the stream must carry exactly one event");
    return sent.get(0).build();
  }

  /** Returns the messages of the events which the changes carry. */
  private static List<String> messagesOf(TraceLiveChangesDto changes) {
    List<String> ret = new ArrayList<>();
    changes.getEvents().forEach(event -> ret.add(event.getEvent().get("message").getAsString()));
    return ret;
  }

  /** Returns a root span event of the trace of the tests. */
  private static LogEventData event(String message) {
    LogEventData ret = new LogEventData();
    ret.setTraceId("t1");
    ret.setSpanId("s1");
    ret.setTimeStamp(1);
    ret.setMessage(message);
    ret.setServiceName("service");
    return ret;
  }

  /** Returns what the persister reports for the event. */
  private static PersistedEvent persisted(LogEventData event, Long exceptionId) {
    PersistedEvent ret = new PersistedEvent();
    ret.setEvent(event);
    ret.setExceptionId(exceptionId);
    return ret;
  }
}
