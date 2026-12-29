package org.dlog.webapp.controllers;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.dlog.webapp.db.ExceptionOccurrenceDto;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.AffectedString;
import org.dlog.webapp.db.dao.ExceptionCount;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.security.DLogRoles;
import org.dlog.webapp.utils.TimeZones;
import org.springframework.security.access.annotation.Secured;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.summerb.security.api.Roles;
import org.summerb.utils.easycrud.api.dto.Top;

@Controller
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG_READ})
public class ExceptionsController {
  private final ExceptionHashRowService exceptionHashRowService;
  private final ExceptionInstanceRowService exceptionInstanceRowService;
  private final SpanRowService spanRowService;

  public ExceptionsController(
      ExceptionHashRowService exceptionHashRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      SpanRowService spanRowService) {
    this.exceptionHashRowService = exceptionHashRowService;
    this.exceptionInstanceRowService = exceptionInstanceRowService;
    this.spanRowService = spanRowService;
  }

  @GetMapping("/exceptions")
  public String exceptionsPage(
      Model model,
      @RequestParam(name = "tf", required = false) String timeframeCode,
      @RequestParam(name = "sort", required = false) String sort,
      @CookieValue(name = TimeZones.COOKIE_NAME, required = false) String timezoneCookie) {
    Timeframe tf = Timeframe.fromCode(timeframeCode);
    long since = calculateSince(System.currentTimeMillis(), tf, TimeZones.resolve(timezoneCookie));
    ExceptionSort currentSort = ExceptionSort.fromRequestValue(sort);

    model.addAttribute("items", findOccurrencesSince(since, currentSort));
    model.addAttribute("tf", tf.getCode());
    model.addAttribute("sort", currentSort == null ? null : currentSort.getRequestValue());

    return "exceptions";
  }

  /**
   * Finds every exception seen since the given moment, with its number of occurrences and the users
   * and the services its occurrences came from, ordered as the page asks.
   */
  private List<ExceptionOccurrenceDto> findOccurrencesSince(long since, ExceptionSort sort) {
    List<ExceptionCount> counts = exceptionInstanceRowService.getExceptionCountsSince(since);
    Map<Long, ExceptionOccurrenceDto> occurrencesById = new HashMap<>();
    for (ExceptionHashRow exception :
        exceptionHashRowService.getByIds(counts, ExceptionCount::getExceptionId)) {
      ExceptionOccurrenceDto occurrence = new ExceptionOccurrenceDto();
      occurrence.setRow(exception);
      occurrencesById.put(exception.getId(), occurrence);
    }
    for (ExceptionCount count : counts) {
      occurrencesById.get(count.getExceptionId()).setCount(count.getCount());
    }
    for (AffectedString affectedUser : exceptionInstanceRowService.getAffectedUsersSince(since)) {
      occurrencesById
          .get(affectedUser.getExceptionId())
          .getAffectedUsers()
          .add(affectedUser.getStr());
    }
    for (AffectedString affectedService :
        exceptionInstanceRowService.getAffectedServicesSince(since)) {
      occurrencesById
          .get(affectedService.getExceptionId())
          .getAffectedServices()
          .add(affectedService.getStr());
    }
    return occurrencesById.values().stream().sorted(ExceptionSort.order(sort)).toList();
  }

  @GetMapping("/exception/{id}")
  public String exceptionInfo(
      Model model,
      @PathVariable("id") long id,
      @RequestParam(name = "tf", required = false) String timeframeCode,
      @CookieValue(name = TimeZones.COOKIE_NAME, required = false) String timezoneCookie) {
    Timeframe tf = Timeframe.fromCode(timeframeCode);
    long since = calculateSince(System.currentTimeMillis(), tf, TimeZones.resolve(timezoneCookie));

    ExceptionHashRow row = exceptionHashRowService.findById(id);
    if (row == null) {
      model.addAttribute("error", "Exception hash not found: " + id);
      return "exception-info";
    }

    List<ExceptionInstanceRow> instances = findInstancesSince(row, since);
    Map<String, SpanRow> spansById = findSpansOf(instances);

    model.addAttribute("row", row);
    model.addAttribute("instances", instances);
    model.addAttribute("spansById", spansById);
    model.addAttribute("tf", tf.getCode());

    return "exception-info";
  }

  /** Finds the newest hundred occurrences of the exception which were seen since the moment. */
  private List<ExceptionInstanceRow> findInstancesSince(ExceptionHashRow exception, long since) {
    return exceptionInstanceRowService
        .query()
        .eq(ExceptionInstanceRow::getExceptionId, exception.getId())
        .ge(ExceptionInstanceRow::getSeenAt, since)
        .find(
            new Top(100),
            exceptionInstanceRowService.orderBy(ExceptionInstanceRow::getSeenAt).desc())
        .getItems();
  }

  /**
   * Finds the spans of the occurrences by their ids. An occurrence whose span was cleaned up is
   * left out, and the page shows what the occurrence itself keeps.
   */
  private Map<String, SpanRow> findSpansOf(List<ExceptionInstanceRow> instances) {
    Map<String, SpanRow> ret = new HashMap<>();
    List<ExceptionInstanceRow> instancesWithSpan =
        instances.stream().filter(instance -> instance.getSpanId() != null).toList();
    if (!instancesWithSpan.isEmpty()) {
      spanRowService
          .getByIds(instancesWithSpan, ExceptionInstanceRow::getSpanId)
          .forEach(span -> ret.put(span.getId(), span));
    }
    return ret;
  }

  private long calculateSince(long nowMillis, Timeframe tf, ZoneId tz) {
    return switch (tf) {
      case LAST_HOUR -> nowMillis - 60L * 60_000L;
      case TODAY -> {
        LocalDate today = Instant.ofEpochMilli(nowMillis).atZone(tz).toLocalDate();
        yield today
            .atStartOfDay()
            .atZone(tz)
            .withZoneSameInstant(ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli();
      }
      case LAST_7_DAYS -> nowMillis - 7L * 24L * 60L * 60_000L;
      case LAST_30_DAYS -> nowMillis - 30L * 24L * 60L * 60_000L;
      default -> nowMillis - 30L * 60_000L;
    };
  }
}
