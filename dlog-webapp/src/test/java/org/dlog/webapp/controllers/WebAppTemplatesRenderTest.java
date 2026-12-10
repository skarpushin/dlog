package org.dlog.webapp.controllers;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.dlog.webapp.db.ExceptionOccurrenceReportItem;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.metrics.MetricsData;
import org.dlog.webapp.utils.TimeZones;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.summerb.utils.easycrud.api.dto.PagerParams;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.IServletWebExchange;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

/**
 * Renders all WebUI templates with a standalone Thymeleaf engine.
 *
 * <p>Serves two purposes: checks the timezone selector markup on the index page (positioned in the
 * menu before the user name, defaulting to UTC, honoring the selected zone) and verifies that all
 * pages render timestamps in the {@code tz} model attribute -- which also guards against stale
 * references to the removed hard-coded {@code IndexController.TZ} constant.
 */
class WebAppTemplatesRenderTest {
  private static final long TIMESTAMP = 1704067200123L; // 2024-01-01T00:00:00.123 UTC
  private static final DateTimeFormatter FORMAT = IndexController.DATE_TIME_W_SECONDS_FORMAT;

  private SpringTemplateEngine templateEngine;

  @BeforeEach
  void setUp() {
    ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
    resolver.setPrefix("templates/");
    resolver.setSuffix(".html");
    resolver.setTemplateMode(TemplateMode.HTML);
    resolver.setCharacterEncoding("UTF-8");

    templateEngine = new SpringTemplateEngine();
    templateEngine.setTemplateResolver(resolver);
  }

  @Test
  void indexMustRenderTimezoneSelectorBeforeUserNameWithUtcSelectedByDefault() {
    Map<String, Object> model = indexModel(TimeZones.DEFAULT_ZONE, TIMESTAMP);
    String html = render("index", model);

    assertTrue(html.contains("<select id=\"timezone-select\""), "selector must be present");
    assertTrue(
        optionFor(html, TimeZones.DEFAULT_ZONE.getId()).contains("selected"),
        "UTC must be selected by default");
    assertFalse(
        optionFor(html, "Europe/Berlin").contains("selected"),
        "other zones must not be selected by default");
    assertTrue(
        html.indexOf("timezone-select") < html.indexOf("test.user@example.com"),
        "selector must be placed in the menu before the user name");
    assertTrue(
        html.contains("document.cookie = 'timezone='"),
        "selector must persist the choice in the cookie");
  }

  @Test
  void indexMustMarkSelectedTimezoneOption() {
    ZoneId zone = ZoneId.of("Europe/Berlin");
    String html = render("index", indexModel(zone, TIMESTAMP));

    assertTrue(optionFor(html, zone.getId()).contains("selected"), "selected zone must be marked");
    assertFalse(
        optionFor(html, TimeZones.DEFAULT_ZONE.getId()).contains("selected"),
        "UTC must not stay selected when another zone is chosen");
  }

  @Test
  void exceptionsMustRenderTimestampsInTz() {
    Map<String, Object> model = sharedModel(TimeZones.DEFAULT_ZONE);
    model.put("tf", "30m");

    ExceptionHashRow row = new ExceptionHashRow();
    row.setId(42L);
    row.setLastSeenAt(TIMESTAMP);
    row.setMessageChainExample("java.lang.RuntimeException: boom");
    row.setStackTraceExample("at org.dlog.Boom.run(Boom.java:1)");

    ExceptionOccurrenceReportItem item = new ExceptionOccurrenceReportItem();
    item.setRow(row);
    item.setCount(3);
    item.getAffectedUsers().add("user.user@domain.com");
    item.getAffectedServices().add("it-service");
    model.put("items", List.of(item));

    String html = render("exceptions", model);
    assertTrue(
        html.contains(formatAt(TIMESTAMP, TimeZones.DEFAULT_ZONE)),
        "exceptions page must render lastSeenAt in tz");
  }

  @Test
  void exceptionInfoMustRenderTimestampsInTz() {
    Map<String, Object> model = sharedModel(TimeZones.DEFAULT_ZONE);
    model.put("tf", "30m");

    ExceptionHashRow row = new ExceptionHashRow();
    row.setId(42L);
    row.setLastSeenAt(TIMESTAMP);
    row.setSnoozeAlerts(false);
    row.setMessageChainExample("java.lang.RuntimeException: boom");
    row.setStackTraceExample("at org.dlog.Boom.run(Boom.java:1)");
    model.put("row", row);

    ExceptionInstanceRow instance = new ExceptionInstanceRow();
    instance.setSeenAt(TIMESTAMP);
    instance.setTraceId("t1");
    instance.setSpanId("t1");
    instance.setUserId("user.user@domain.com");
    instance.setServiceName("it-service");
    instance.setServiceVersion("1.0");
    instance.setAction("do work");
    model.put("instances", List.of(instance));

    String html = render("exception-info", model);
    assertTrue(
        html.contains(formatAt(TIMESTAMP, TimeZones.DEFAULT_ZONE)),
        "exception-info page must render lastSeenAt and seenAt in tz");
  }

  @Test
  void metricsMustRenderTimestampsInTz() {
    Map<String, Object> model = sharedModel(TimeZones.DEFAULT_ZONE);

    MetricsData metrics = new MetricsData();
    metrics.setTracesCount(5);
    metrics.setOldestTraceAt(TIMESTAMP);
    metrics.setStoredLogsSizeBytes(123456);
    metrics.setStoredLogsSizeAtMillis(TIMESTAMP);
    metrics.setIndexDbSizeBytes(654321);
    metrics.setDatabaseProductName("PostgreSQL");
    metrics.setEventsCountLast5Minutes(10);
    metrics.setEventsCountLast30Minutes(20);
    metrics.setEventsPerSecondLast5Minutes(0.033);
    metrics.setEventsPerSecondLast30Minutes(0.011);
    model.put("metrics", metrics);

    String html = render("metrics", model);
    assertTrue(
        html.contains(formatAt(TIMESTAMP, TimeZones.DEFAULT_ZONE)),
        "metrics page must render oldestTraceAt and storedLogsSizeAtMillis in tz");
  }

  @Test
  void indexMustRenderExcLinkAsDashedLinkForTraceWithException() {
    Map<String, Object> model = indexModel(TimeZones.DEFAULT_ZONE, TIMESTAMP);
    spanRowFrom(model).setHasException(true);
    String html = render("index", model);

    assertTrue(
        html.contains("class=\"exc-link\""),
        "dashed link must be rendered for the trace with exception");
    assertTrue(html.contains("data-trace-id=\"t1\""), "link must carry the trace id");
    assertTrue(html.contains("Yes"), "link text must be Yes");
    assertTrue(html.contains("id=\"exc-overlay\""), "exceptions popup must be present");
    assertTrue(
        html.contains("data-api-url-base=\"/rest/traces\""),
        "popup must know the REST API base url");
    assertTrue(
        html.contains("data-details-url-base=\"/exception/\""),
        "popup must know the details page base url");
    assertTrue(
        html.contains("data-tz=\"UTC\""), "popup must know the timezone to format timestamps");
    assertTrue(
        html.contains("querySelectorAll('a.exc-link')"),
        "popup script must react to clicks on the Yes link");
    assertTrue(
        Pattern.compile("function load\\(traceId\\) \\{\\s*toggle\\(true\\);")
            .matcher(html)
            .find(),
        "clicking the link must open the popup: load() has to show the overlay");
  }

  @Test
  void indexExceptionsPopupMustUseNormalFontHighlightLinkAndDetailsIcon() {
    Map<String, Object> model = indexModel(TimeZones.DEFAULT_ZONE, TIMESTAMP);
    spanRowFrom(model).setHasException(true);
    String html = render("index", model);

    assertTrue(
        Pattern.compile("\\.exc-dialog \\{[^}]*font-size: 0\\.9em;", Pattern.DOTALL)
            .matcher(html)
            .find(),
        "popup text must be the same size as the index page table text");
    assertTrue(
        Pattern.compile("\\.exc-message \\{[^}]*font-size: 0\\.9rem;", Pattern.DOTALL)
            .matcher(html)
            .find(),
        "popup message must use the normal font size, not the small monospace default");
    assertTrue(
        Pattern.compile("\\.exc-link\\.active \\{[^}]*background-color", Pattern.DOTALL)
            .matcher(html)
            .find(),
        "the Yes link of the open popup must be highlighted with a background");
    assertTrue(
        html.contains("classList.add('active')") && html.contains("classList.remove('active')"),
        "popup script must highlight the link while open and unhighlight on close");
    assertTrue(
        html.contains("exc-item-body")
            && html.contains("title=\"Open exception details\"")
            && html.contains("<svg"),
        "exception details must be an icon link on the right of the message chain");
    assertFalse(
        html.contains(">Exception details<"),
        "text details link must be replaced by the icon");
  }

  @Test
  void indexMustNotRenderExcLinkForTraceWithoutException() {
    Map<String, Object> model = indexModel(TimeZones.DEFAULT_ZONE, TIMESTAMP);
    String html = render("index", model);

    assertFalse(html.contains("class=\"exc-link\""), "no link when trace has no exception");
  }

  private static SpanRow spanRowFrom(Map<String, Object> model) {
    SpansResponseDto result = (SpansResponseDto) model.get("result");
    return result.getItems().get(0).getRow();
  }

  private static Map<String, Object> sharedModel(ZoneId tz) {
    Map<String, Object> ret = new HashMap<>();
    ret.put("currentUserName", "test.user@example.com");
    ret.put("tz", tz);
    ret.put("availableTimeZones", TimeZones.availableZones());
    return ret;
  }

  private static Map<String, Object> indexModel(ZoneId tz, long finishedAt) {
    Map<String, Object> ret = sharedModel(tz);
    ret.put("fromDateTime", "");
    ret.put("tillDateTime", "");
    ret.put("filterByUser", null);
    ret.put("filterByService", null);
    ret.put("filterByAction", null);
    ret.put("showNonRootSpans", false);
    ret.put("onlyExceptions", false);
    ret.put("showNoTraceId", false);
    ret.put("filterByLogContains", null);

    SpanRow row = new SpanRow();
    row.setId("t1");
    row.setParentSpanId("");
    row.setTraceId("t1");
    row.setStartedAt(finishedAt - 1_000);
    row.setFinishedAt(finishedAt);
    row.setServiceName("it-service");
    row.setServiceVersion("1.0");
    row.setNodeIp("10.0.0.1");
    row.setNodeName("node-1");
    row.setAction("do work");
    row.setUserId("user.user@domain.com");
    row.setIp("10.0.0.2");
    row.setHasException(false);
    row.setNoTraceId(false);

    SpanDto dto = new SpanDto();
    dto.setRow(row);
    dto.setTimestamp(formatAt(finishedAt, tz));

    SpansResponseDto result = new SpansResponseDto();
    result.setTimezone(tz);
    result.setTotalResults(1);
    result.setPagerParams(new PagerParams(0, 150));
    result.setItems(List.of(dto));
    ret.put("result", result);

    ret.put("pager", List.of());
    ret.put("offset", 0);
    ret.put("max", 150);
    ret.put("querySuffix", "");
    return ret;
  }

  private String render(String template, Map<String, Object> model) {
    // templates use context-relative @{/...} links, so a web exchange is required
    MockHttpServletRequest request = new MockHttpServletRequest();
    IServletWebExchange exchange =
        JakartaServletWebApplication.buildApplication(request.getServletContext())
            .buildExchange(request, new MockHttpServletResponse());
    WebContext context = new WebContext(exchange, Locale.ENGLISH, model);
    return templateEngine.process(template, context);
  }

  private static String optionFor(String html, String zone) {
    int valueAttr = html.indexOf("value=\"" + zone + "\"");
    if (valueAttr < 0) {
      return "";
    }
    int tagStart = html.lastIndexOf("<option", valueAttr);
    int tagEnd = html.indexOf("</option>", valueAttr);
    return tagStart >= 0 && tagEnd > tagStart ? html.substring(tagStart, tagEnd) : "";
  }

  private static String formatAt(long epochMillis, ZoneId zone) {
    return FORMAT.format(Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDateTime());
  }
}
