package org.dlog.client.code;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.dlog.client.code.api.DLogContextKeys;
import org.dlog.client.code.api.LogSpan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/**
 * Verifies the span lifecycle exposed by {@link DLogContextHolder}, in particular the ability to
 * open a nested span based only on traceId and parentSpanId (as received e.g. from HTTP headers)
 * with the new span's ID being generated automatically.
 */
class DLogContextHolderTest {

  @AfterEach
  void clearMdc() {
    for (String key :
        List.of(
            DLogContextKeys.DLOG_TRACE_ID,
            DLogContextKeys.DLOG_SPAN_ID,
            DLogContextKeys.DLOG_PARENT_SPAN_ID,
            DLogContextKeys.DLOG_ACTION,
            DLogContextKeys.DLOG_IP,
            DLogContextKeys.DLOG_USER,
            DLogContextKeys.DLOG_TENANT_ID)) {
      MDC.remove(key);
    }
  }

  @Test
  void nestedSpanFromIdsGeneratesSpanIdAndBecomesCurrent() {
    try (LogSpan span = DLogContextHolder.nestedSpan("trace-abc", "parent-span-xyz")) {
      assertEquals("trace-abc", span.getTraceId());
      assertEquals("parent-span-xyz", span.getParentSpanId());
      assertNotNull(span.getSpanId(), "span ID must be generated");
      assertNotEquals("parent-span-xyz", span.getSpanId());
      assertNotEquals("trace-abc", span.getSpanId());

      assertEquals(span, DLogContextHolder.getIfPresent());
      assertEquals("trace-abc", MDC.get(DLogContextKeys.DLOG_TRACE_ID));
      assertEquals("parent-span-xyz", MDC.get(DLogContextKeys.DLOG_PARENT_SPAN_ID));
      assertEquals(span.getSpanId(), MDC.get(DLogContextKeys.DLOG_SPAN_ID));
      assertNull(MDC.get(DLogContextKeys.DLOG_ACTION));
    }

    assertNull(DLogContextHolder.getIfPresent());
    assertNull(MDC.get(DLogContextKeys.DLOG_TRACE_ID));
    assertNull(MDC.get(DLogContextKeys.DLOG_SPAN_ID));
    assertNull(MDC.get(DLogContextKeys.DLOG_PARENT_SPAN_ID));
  }

  @Test
  void nestedSpanFromIdsWithActionNameSetsAction() {
    try (LogSpan ignored =
        DLogContextHolder.nestedSpan("trace-abc", "parent-span-xyz", "HandleIncomingRequest")) {
      assertEquals("HandleIncomingRequest", MDC.get(DLogContextKeys.DLOG_ACTION));
      assertEquals(ignored, DLogContextHolder.getIfPresent());
    }

    assertNull(MDC.get(DLogContextKeys.DLOG_ACTION));
  }

  @Test
  void nestedSpanFromIdsRestoresPreviousSpanOnClose() {
    try (LogSpan root = DLogContextHolder.rootSpan()) {
      try (LogSpan middle = DLogContextHolder.nestedSpan(root, "middle-action")) {
        // span built from explicit traceId + parentSpanId (e.g. received from incoming headers)
        try (LogSpan fromIds =
            DLogContextHolder.nestedSpan(root.getTraceId(), middle.getSpanId())) {
          assertEquals(root.getTraceId(), fromIds.getTraceId());
          assertEquals(middle.getSpanId(), fromIds.getParentSpanId());
          assertNotNull(fromIds.getSpanId());
          assertNotEquals(middle.getSpanId(), fromIds.getSpanId());
          assertEquals(fromIds.getSpanId(), MDC.get(DLogContextKeys.DLOG_SPAN_ID));
          assertEquals(middle.getSpanId(), MDC.get(DLogContextKeys.DLOG_PARENT_SPAN_ID));
        }

        // previous span is restored together with its logging context
        assertEquals(middle, DLogContextHolder.getIfPresent());
        assertEquals(middle.getSpanId(), MDC.get(DLogContextKeys.DLOG_SPAN_ID));
        assertEquals("middle-action", MDC.get(DLogContextKeys.DLOG_ACTION));
        assertEquals(root.getSpanId(), MDC.get(DLogContextKeys.DLOG_PARENT_SPAN_ID));
      }

      assertEquals(root, DLogContextHolder.getIfPresent());
      assertEquals(root.getSpanId(), MDC.get(DLogContextKeys.DLOG_SPAN_ID));
    }

    assertNull(DLogContextHolder.getIfPresent());
    assertNull(MDC.get(DLogContextKeys.DLOG_TRACE_ID));
    assertNull(MDC.get(DLogContextKeys.DLOG_SPAN_ID));
    assertNull(MDC.get(DLogContextKeys.DLOG_PARENT_SPAN_ID));
    assertNull(MDC.get(DLogContextKeys.DLOG_ACTION));
  }

  @Test
  void tenantIdIsStampedIntoMdcLikeUserAndDoesNotLeakOnClose() {
    try (LogSpan root = DLogContextHolder.rootSpan()) {
      root.setTenantId("tenant-42");
      assertEquals("tenant-42", MDC.get(DLogContextKeys.DLOG_TENANT_ID));

      // nested spans in the same thread keep seeing the stamped tenant via the MDC snapshot,
      // exactly like user/action
      try (LogSpan nested = DLogContextHolder.newSpan("nested-action")) {
        assertEquals("tenant-42", MDC.get(DLogContextKeys.DLOG_TENANT_ID));

        // re-stamping inside a nested span stays scoped to it
        nested.setTenantId("tenant-43");
        assertEquals("tenant-43", MDC.get(DLogContextKeys.DLOG_TENANT_ID));
      }

      // closing the nested span must restore the parent's tenant, not leak the nested one
      assertEquals("tenant-42", MDC.get(DLogContextKeys.DLOG_TENANT_ID));
    }

    // closing the root span must clear the tenant from the MDC
    assertNull(DLogContextHolder.getIfPresent());
    assertNull(MDC.get(DLogContextKeys.DLOG_TENANT_ID));
  }

  @Test
  void nestedSpanFromIdsRejectsNullTraceIdAndNullParentSpanId() {
    assertThrows(NullPointerException.class, () -> openNestedSpan(null, "parent-span-xyz"));
    assertThrows(NullPointerException.class, () -> openNestedSpan("trace-abc", null));
  }

  // The NPE is raised before any span is created, so nothing leaks here
  private static void openNestedSpan(String traceId, String parentSpanId) {
    //noinspection resource
    DLogContextHolder.nestedSpan(traceId, parentSpanId);
  }
}
