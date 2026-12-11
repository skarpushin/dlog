package org.dlog.webapp.db.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.easycrud.query.OrderByBuilder;
import org.summerb.easycrud.query.Query;
import org.summerb.methodCapturers.PropertyNameResolver;
import org.summerb.methodCapturers.SerializableFunction;

class TraceSpansRestControllerTest {
  private final SpanRowService spanRowService = mock(SpanRowService.class);
  // created in setUp: the controller constructor already resolves the OrderBy, so it must be
  // built after the mock stubbing
  private TraceSpansRestController controller;

  private Query<String, SpanRow> query;

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    query = mock(Query.class, Mockito.RETURNS_SELF);
    when(spanRowService.query()).thenReturn(query);

    // real OrderByBuilder on top of a stubbed resolver, so orderBy(...).asc() is exercised as is
    PropertyNameResolver<SpanRow> resolver = mock(PropertyNameResolver.class);
    when(resolver.resolve(any())).thenReturn("started_at");
    when(spanRowService.orderBy(any(SerializableFunction.class)))
        .thenAnswer(inv -> new OrderByBuilder<>(resolver, inv.getArgument(0)));

    // created after stubbing: the controller constructor already resolves the OrderBy
    controller = new TraceSpansRestController(spanRowService);
  }

  @Test
  void returnsAllSpansOfTheTraceOrderedByStartedAt() {
    SpanRow first = span("t1", "t1", "", 1000);
    SpanRow second = span("s2", "t1", "t1", 2000);
    when(query.findAll(any(OrderBy[].class))).thenReturn(List.of(first, second));

    List<SpanRow> ret = controller.getTraceSpans("t1");

    assertEquals(2, ret.size());
    assertEquals("t1", ret.get(0).getId());
    assertEquals("s2", ret.get(1).getId());
    assertEquals("t1", ret.get(1).getParentSpanId());
    assertEquals("child-action", ret.get(1).getAction());
  }

  @Test
  void unknownTraceYieldsEmptyList() {
    when(query.findAll(any(OrderBy[].class))).thenReturn(List.of());

    List<SpanRow> ret = controller.getTraceSpans("no-such-trace");

    assertTrue(ret.isEmpty());
  }

  @Test
  void queriesFilteredByTraceIdOrderedByStartedAtAscending() {
    when(query.findAll(any(OrderBy[].class))).thenReturn(List.of());

    controller.getTraceSpans("t1");

    verify(query).eq(any(SerializableFunction.class), eq("t1"));
    ArgumentCaptor<OrderBy[]> orderByCaptor = ArgumentCaptor.forClass(OrderBy[].class);
    verify(query).findAll(orderByCaptor.capture());
    assertEquals(1, orderByCaptor.getValue().length);
    assertEquals("started_at", orderByCaptor.getValue()[0].getFieldName());
    assertEquals(OrderBy.ORDER_ASC, orderByCaptor.getValue()[0].getDirection());
  }

  @Test
  void blankTraceIdIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> controller.getTraceSpans(" "));
    assertThrows(IllegalArgumentException.class, () -> controller.getTraceSpans(null));
    // no query must be issued for a blank id (orderBy at construction time is not a query)
    verifyNoInteractions(query);
  }

  private static SpanRow span(String id, String traceId, String parentSpanId, long startedAt) {
    SpanRow ret = new SpanRow();
    ret.setId(id);
    ret.setTraceId(traceId);
    ret.setParentSpanId(parentSpanId);
    ret.setStartedAt(startedAt);
    ret.setFinishedAt(startedAt + 100);
    ret.setServiceName("it-service");
    ret.setAction(id.equals(traceId) ? "root-action" : "child-action");
    return ret;
  }
}
