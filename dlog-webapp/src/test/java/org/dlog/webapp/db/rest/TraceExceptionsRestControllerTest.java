package org.dlog.webapp.db.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.easycrud.query.OrderByBuilder;
import org.summerb.easycrud.query.Query;
import org.summerb.methodCapturers.PropertyNameResolver;
import org.summerb.methodCapturers.SerializableFunction;
import org.summerb.utils.easycrud.api.dto.PagerParams;
import org.summerb.utils.easycrud.api.dto.PaginatedList;
import org.summerb.utils.easycrud.api.dto.Top;

class TraceExceptionsRestControllerTest {
  private static final long TIMESTAMP = 1704067200123L; // 2024-01-01T00:00:00.123 UTC

  private final ExceptionInstanceRowService instanceService =
      mock(ExceptionInstanceRowService.class);
  private final ExceptionHashRowService hashService = mock(ExceptionHashRowService.class);
  private final TraceExceptionsRestController controller =
      new TraceExceptionsRestController(instanceService, hashService);

  private Query<Long, ExceptionInstanceRow> query;

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    query = mock(Query.class, Mockito.RETURNS_SELF);
    when(instanceService.query()).thenReturn(query);

    // real OrderByBuilder on top of a stubbed resolver, so orderBy(...).desc() is exercised as is
    PropertyNameResolver<ExceptionInstanceRow> resolver = mock(PropertyNameResolver.class);
    when(resolver.resolve(any())).thenReturn("seen_at");
    when(instanceService.orderBy(any(SerializableFunction.class)))
        .thenAnswer(inv -> new OrderByBuilder<>(resolver, inv.getArgument(0)));
  }

  @Test
  void returnsAllInstancesWithMessageChainExampleAndDetailsId() {
    stubFindReturning(
        List.of(instance(1L, 42L, TIMESTAMP, "t1"), instance(2L, 43L, TIMESTAMP + 5_000, "t1")));

    ExceptionHashRow hashRow = new ExceptionHashRow();
    hashRow.setId(42L);
    hashRow.setMessageChainExample("java.lang.RuntimeException: boom");
    when(hashService.getMapByIds(any(Collection.class), any(Function.class)))
        .thenReturn(Map.of(42L, hashRow));

    List<TraceExceptionDto> ret = controller.getTraceExceptions("t1", "Europe/Berlin");

    assertEquals(2, ret.size(), "several exceptions can be recorded within one trace");
    TraceExceptionDto dto = ret.get(0);
    assertEquals(42L, dto.getExceptionId());
    assertEquals("2024-01-01 01:00:00.123", dto.getSeenAt());
    assertEquals("t1", dto.getTraceId());
    assertEquals("t1", dto.getSpanId());
    assertEquals("user.user@domain.com", dto.getUserId());
    assertEquals("it-service", dto.getServiceName());
    assertEquals("1.0", dto.getServiceVersion());
    assertEquals("do work", dto.getAction());
    assertEquals("java.lang.RuntimeException: boom", dto.getMessageChainExample());
    // hash row purged while its instance still exists - example is missing, rest is intact
    assertEquals(43L, ret.get(1).getExceptionId());
    assertNull(ret.get(1).getMessageChainExample());
  }

  @Test
  void absentTzFallsBackToUtc() {
    stubFindReturning(List.of(instance(1L, 42L, TIMESTAMP, "t1")));
    when(hashService.getMapByIds(any(Collection.class), any(Function.class))).thenReturn(Map.of());

    List<TraceExceptionDto> ret = controller.getTraceExceptions("t1", null);

    assertEquals("2024-01-01 00:00:00.123", ret.get(0).getSeenAt());
  }

  @Test
  void invalidTzFallsBackToUtc() {
    stubFindReturning(List.of(instance(1L, 42L, TIMESTAMP, "t1")));
    when(hashService.getMapByIds(any(Collection.class), any(Function.class))).thenReturn(Map.of());

    List<TraceExceptionDto> ret = controller.getTraceExceptions("t1", "not-a-zone");

    assertEquals("2024-01-01 00:00:00.123", ret.get(0).getSeenAt());
  }

  @Test
  void unknownTraceYieldsEmptyList() {
    stubFindReturning(List.of());

    List<TraceExceptionDto> ret = controller.getTraceExceptions("no-such-trace", null);

    assertTrue(ret.isEmpty());
  }

  @Test
  @SuppressWarnings("unchecked")
  void queriesTop100NewestFirstFilteredByTraceId() {
    stubFindReturning(List.of());

    controller.getTraceExceptions("t1", null);

    verify(query).eq(any(SerializableFunction.class), eq("t1"));
    ArgumentCaptor<PagerParams> pagerCaptor = ArgumentCaptor.forClass(PagerParams.class);
    ArgumentCaptor<OrderBy[]> orderByCaptor = ArgumentCaptor.forClass(OrderBy[].class);
    verify(query).find(pagerCaptor.capture(), orderByCaptor.capture());
    PagerParams pagerParams = pagerCaptor.getValue();
    assertTrue(Top.is(pagerParams), "top-based query must be used");
    assertEquals(100, pagerParams.getMax());
    assertEquals(1, orderByCaptor.getValue().length);
    assertEquals("seen_at", orderByCaptor.getValue()[0].getFieldName());
    assertEquals(OrderBy.ORDER_DESC, orderByCaptor.getValue()[0].getDirection());
  }

  @Test
  void blankTraceIdIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> controller.getTraceExceptions(" ", null));
    assertThrows(IllegalArgumentException.class, () -> controller.getTraceExceptions(null, null));
    verifyNoInteractions(instanceService, hashService);
  }

  private void stubFindReturning(List<ExceptionInstanceRow> instances) {
    when(query.find(any(PagerParams.class), any(OrderBy[].class)))
        .thenReturn(new PaginatedList<>(new Top(100), instances, instances.size()));
  }

  private static ExceptionInstanceRow instance(
      long id, long exceptionId, long seenAt, String traceId) {
    ExceptionInstanceRow ret = new ExceptionInstanceRow();
    ret.setId(id);
    ret.setExceptionId(exceptionId);
    ret.setSeenAt(seenAt);
    ret.setTraceId(traceId);
    ret.setSpanId(traceId);
    ret.setUserId("user.user@domain.com");
    ret.setServiceName("it-service");
    ret.setServiceVersion("1.0");
    ret.setAction("do work");
    return ret;
  }
}
