package org.dlog.webapp.db.rest;

import com.google.common.base.Preconditions;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.dlog.webapp.config.DLogRoles;
import org.dlog.webapp.controllers.IndexController;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.utils.TimeZones;
import org.springframework.security.access.annotation.Secured;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.summerb.security.api.Roles;
import org.summerb.utils.easycrud.api.dto.Top;

/**
 * Read-only JSON API for retrieving exception instances recorded within a single trace.
 *
 * <p>{@code GET /rest/traces/{traceId}/exceptions} returns all exception instances associated with
 * the given trace, newest first (up to {@code Top(100)}). Several different exceptions can be
 * recorded within one trace, so each item carries the example of the message chain of its parent
 * exception hash (may be missing if the hash row was cleaned up) plus the id of that hash to link
 * to the exception details page. A trace without recorded exceptions yields an empty list.
 *
 * <p>Timestamps are rendered in the zone given by the optional {@code tz} parameter; an absent,
 * blank or unrecognized value falls back to {@link TimeZones#DEFAULT_ZONE}, mirroring how the WebUI
 * resolves the timezone cookie.
 */
@RestController
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG})
public class TraceExceptionsRestController {
  private final ExceptionInstanceRowService exceptionInstanceRowService;
  private final ExceptionHashRowService exceptionHashRowService;

  public TraceExceptionsRestController(
      ExceptionInstanceRowService exceptionInstanceRowService,
      ExceptionHashRowService exceptionHashRowService) {
    this.exceptionInstanceRowService = exceptionInstanceRowService;
    this.exceptionHashRowService = exceptionHashRowService;
  }

  @GetMapping("/rest/traces/{traceId}/exceptions")
  public List<TraceExceptionDto> getTraceExceptions(
      @PathVariable("traceId") String traceId,
      @RequestParam(name = "tz", required = false) String timezone) {
    Preconditions.checkArgument(StringUtils.hasText(traceId), "Trace ID required");
    ZoneId tz = TimeZones.resolve(timezone);

    List<ExceptionInstanceRow> instances =
        exceptionInstanceRowService
            .query()
            .eq(ExceptionInstanceRow::getTraceId, traceId)
            .find(
                new Top(100),
                exceptionInstanceRowService.orderBy(ExceptionInstanceRow::getSeenAt).desc())
            .getItems();

    // Resolve the parent hash of every instance to enrich items with the message example
    Map<Long, ExceptionHashRow> hashRows =
        exceptionHashRowService.getMapByIds(instances, ExceptionInstanceRow::getExceptionId);

    List<TraceExceptionDto> ret = new ArrayList<>(instances.size());
    for (ExceptionInstanceRow instance : instances) {
      ret.add(toDto(instance, hashRows.get(instance.getExceptionId()), tz));
    }
    return ret;
  }

  private static TraceExceptionDto toDto(
      ExceptionInstanceRow instance, ExceptionHashRow hashRow, ZoneId tz) {
    TraceExceptionDto ret = new TraceExceptionDto();
    ret.setExceptionId(instance.getExceptionId());
    ret.setSeenAt(formatTimestamp(instance.getSeenAt(), tz));
    ret.setTraceId(instance.getTraceId());
    ret.setSpanId(instance.getSpanId());
    ret.setUserId(instance.getUserId());
    ret.setServiceName(instance.getServiceName());
    ret.setServiceVersion(instance.getServiceVersion());
    ret.setAction(instance.getAction());
    if (hashRow != null) {
      ret.setMessageChainExample(hashRow.getMessageChainExample());
    }
    return ret;
  }

  private static String formatTimestamp(long timestamp, ZoneId tz) {
    return IndexController.DATE_TIME_W_SECONDS_FORMAT.format(
        Instant.ofEpochMilli(timestamp).atZone(tz).toLocalDateTime());
  }
}
