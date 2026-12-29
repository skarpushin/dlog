package org.dlog.webapp.db.rest;

import com.google.common.base.Preconditions;
import java.util.List;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.security.DLogRoles;
import org.springframework.security.access.annotation.Secured;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.security.api.Roles;

/**
 * Exposes a read-only JSON API for retrieving the spans recorded within a single trace.
 *
 * <p>{@code GET /api/traces/{traceId}/spans} returns headers of all spans of the given trace,
 * ordered by start time ascending, so that consumers can build the span call tree. The HTML trace
 * view uses it to offer per-span color coding and selection. A trace without recorded spans yields
 * an empty list.
 */
@RestController
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG_READ})
public class TraceSpansRestController {
  private final SpanRowService spanRowService;
  private final OrderBy orderByStartedAt;

  public TraceSpansRestController(SpanRowService spanRowService) {
    this.spanRowService = spanRowService;
    this.orderByStartedAt = spanRowService.orderBy(SpanRow::getStartedAt).asc();
  }

  @GetMapping("/api/traces/{traceId}/spans")
  public List<SpanRow> getTraceSpans(@PathVariable("traceId") String traceId) {
    Preconditions.checkArgument(StringUtils.hasText(traceId), "Trace ID required");
    return spanRowService.query().eq(SpanRow::getTraceId, traceId).findAll(orderByStartedAt);
  }
}
