package org.dlog.webapp.controllers;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.dlog.webapp.config.DLogRoles;
import org.dlog.webapp.db.ExceptionOccurrenceReportItem;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.AffectedString;
import org.dlog.webapp.db.dao.ExceptionCount;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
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
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG})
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

    // Loading
    List<ExceptionCount> exceptionIdsCounts = exceptionInstanceRowService.getExceptionCounts(since);
    List<AffectedString> affectedUsers = exceptionInstanceRowService.getAffectedUsers(since);
    List<AffectedString> affectedServices = exceptionInstanceRowService.getAffectedServices(since);
    List<ExceptionHashRow> exceptions =
        exceptionHashRowService.getByIds(exceptionIdsCounts, ExceptionCount::getExceptionId);

    // Fulfilling response
    Map<Long, ExceptionOccurrenceReportItem> ret = new HashMap<>();

    // Init rows map
    exceptions.stream()
        .map(
            r -> {
              ExceptionOccurrenceReportItem ri = new ExceptionOccurrenceReportItem();
              ri.setRow(r);
              return ri;
            })
        .forEach(ri -> ret.put(ri.getRow().getId(), ri));

    // Set counts
    exceptionIdsCounts.forEach(r -> ret.get(r.getExceptionId()).setCount(r.getCount()));

    // Set affected users
    affectedUsers.forEach(r -> ret.get(r.getExceptionId()).getAffectedUsers().add(r.getStr()));

    // Set affected services
    affectedServices.forEach(
        r -> ret.get(r.getExceptionId()).getAffectedServices().add(r.getStr()));

    String currentSort = "count_asc".equals(sort) || "count_desc".equals(sort) ? sort : null;
    Comparator<ExceptionOccurrenceReportItem> comparator =
        Comparator.comparingLong(x -> x.getRow().getLastSeenAt());
    if ("count_asc".equals(currentSort)) {
      comparator = Comparator.comparingLong(ExceptionOccurrenceReportItem::getCount);
    } else if ("count_desc".equals(currentSort)) {
      comparator = Comparator.comparingLong(ExceptionOccurrenceReportItem::getCount).reversed();
    }

    model.addAttribute("items", ret.values().stream().sorted(comparator).toList());
    model.addAttribute("tf", tf.getCode());
    model.addAttribute("sort", currentSort);

    return "exceptions";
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

    // Load related instances (filtered by timeframe for practicality)
    List<ExceptionInstanceRow> instances =
        exceptionInstanceRowService
            .query()
            .eq(ExceptionInstanceRow::getExceptionId, row.getId())
            .ge(ExceptionInstanceRow::getSeenAt, since)
            .find(
                new Top(100),
                exceptionInstanceRowService.orderBy(ExceptionInstanceRow::getSeenAt).desc())
            .getItems();

    Map<String, SpanRow> spansById = new HashMap<>();
    List<ExceptionInstanceRow> instancesWithSpan =
        instances.stream().filter(instance -> instance.getSpanId() != null).toList();
    if (!instancesWithSpan.isEmpty()) {
      spanRowService
          .getByIds(instancesWithSpan, ExceptionInstanceRow::getSpanId)
          .forEach(span -> spansById.put(span.getId(), span));
    }

    model.addAttribute("row", row);
    model.addAttribute("instances", instances);
    model.addAttribute("spansById", spansById);
    model.addAttribute("tf", tf.getCode());

    return "exception-info";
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
