package org.dlog.webapp.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Collection;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.AffectedString;
import org.dlog.webapp.db.dao.ExceptionCount;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.summerb.easycrud.query.OrderByBuilder;
import org.summerb.easycrud.query.Query;
import org.summerb.methodCapturers.PropertyNameResolver;
import org.summerb.methodCapturers.SerializableFunction;
import org.summerb.utils.easycrud.api.dto.PagerParams;
import org.summerb.utils.easycrud.api.dto.PaginatedList;
import org.summerb.utils.easycrud.api.dto.Top;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

class ExceptionsControllerTest {
  private final ExceptionHashRowService exceptionHashRowService =
      mock(ExceptionHashRowService.class);
  private final ExceptionInstanceRowService exceptionInstanceRowService =
      mock(ExceptionInstanceRowService.class);
  private final SpanRowService spanRowService = mock(SpanRowService.class);
  private Query<Long, ExceptionInstanceRow> query;
  private MockMvc mockMvc;

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    query = mock(Query.class, Mockito.RETURNS_SELF);
    when(exceptionInstanceRowService.query()).thenReturn(query);

    PropertyNameResolver<ExceptionInstanceRow> resolver = mock(PropertyNameResolver.class);
    when(resolver.resolve(any())).thenReturn("seen_at");
    when(exceptionInstanceRowService.orderBy(any(SerializableFunction.class)))
        .thenAnswer(inv -> new OrderByBuilder<>(resolver, inv.getArgument(0)));

    ClassLoaderTemplateResolver templateResolver = new ClassLoaderTemplateResolver();
    templateResolver.setPrefix("templates/");
    templateResolver.setSuffix(".html");
    templateResolver.setTemplateMode(TemplateMode.HTML);
    templateResolver.setCacheable(false);
    SpringTemplateEngine templateEngine = new SpringTemplateEngine();
    templateEngine.setTemplateResolver(templateResolver);

    ThymeleafViewResolver viewResolver = new ThymeleafViewResolver();
    viewResolver.setTemplateEngine(templateEngine);
    mockMvc =
        MockMvcBuilders.standaloneSetup(
                new ExceptionsController(
                    exceptionHashRowService, exceptionInstanceRowService, spanRowService))
            .setControllerAdvice(new BaseControllerAdvice())
            .setViewResolvers(viewResolver)
            .build();
  }

  @Test
  @SuppressWarnings("unchecked")
  void rendersOccurrenceLinksColumnsAndFallsBackWhenSpanWasRemoved() throws Exception {
    ExceptionHashRow exception = exception();
    when(exceptionHashRowService.findById(42L)).thenReturn(exception);
    ExceptionInstanceRow linkedInstance = instance("trace-1", "span-1", "fallback-user");
    ExceptionInstanceRow missingSpanInstance = instance("trace-2", "purged-span", "retained-user");
    when(query.find(any(PagerParams.class), any()))
        .thenReturn(
            new PaginatedList<>(new Top(100), List.of(linkedInstance, missingSpanInstance), 2));

    SpanRow span = span("trace-1", "span-1");
    when(spanRowService.getByIds(any(Collection.class), any(Function.class)))
        .thenReturn(List.of(span));

    MvcResult result = mockMvc.perform(get("/exception/42")).andExpect(status().isOk()).andReturn();
    String html = result.getResponse().getContentAsString();

    assertTrue(html.contains("/trace/trace-1/raw"));
    assertTrue(html.contains("/trace/trace-1\""));
    assertTrue(html.contains("/span/span-1/raw"));
    assertTrue(html.contains("/span/span-1\""));
    assertTrue(html.contains("span-user"));
    assertTrue(html.contains("span-service"));
    assertTrue(html.contains("tenant-1"));
    assertTrue(html.contains("node-ip-1"));
    assertTrue(html.contains("node-1"));
    assertTrue(html.contains("10.0.0.1"));
    assertTrue(html.contains("1.2.3"));
    assertTrue(html.contains("retained-user"));
    assertTrue(html.contains("retained-service"));
    assertTrue(html.contains("retained-action"));
    assertTrue(html.contains("retained-version"));
    assertTrue(html.contains("User IP"));
    assertTrue(html.contains("Tenant ID"));
    assertTrue(html.contains("Node IP"));
    assertTrue(html.contains("Service Version"));
    assertFalse(html.contains("No exception instances found within the selected timeframe."));
    assertFalse(html.contains(">Exc</th>"));
    assertTrue(html.indexOf("Occurrences") < html.indexOf("Stack trace example"));
    verify(spanRowService).getByIds(any(Collection.class), any(Function.class));
  }

  @Test
  void showsTheFilteredStackTraceAndTheFullOneBehindAToggleWhenTheFilteredOneExists()
      throws Exception {
    ExceptionHashRow exception = exception();
    exception.setFilteredStackTraceExample("own-code-stack");
    when(exceptionHashRowService.findById(42L)).thenReturn(exception);
    when(query.find(any(PagerParams.class), any()))
        .thenReturn(new PaginatedList<>(new Top(100), List.of(), 0));

    String html = getExceptionPageHtml();

    assertFalse(tag(html, "filtered-stack-trace").contains("hidden"), "filtered must be visible");
    assertTrue(tag(html, "full-stack-trace").contains("hidden"), "full must be hidden");
    assertTrue(html.contains(">own-code-stack</div>"));
    assertTrue(html.contains(">exception-stack</div>"));

    // the toggle sits right after the title; its filter icon is "applied" (filled) and it is
    // pressed while the filtered trace is shown, and its label names the state shown
    assertTrue(
        Pattern.compile("<h3>Stack trace example</h3>\\s*<button[^>]*id=\"stack-trace-toggle\"")
            .matcher(html)
            .find(),
        html);
    String toggle = toggleButton(html);
    assertTrue(toggle.contains("class=\"stack-toggle is-filtered\""), toggle);
    assertTrue(toggle.contains("aria-pressed=\"true\""), toggle);
    assertTrue(toggle.contains("<path class=\"funnel\""), toggle);
    assertTrue(
        toggle.contains("<span class=\"stack-toggle-label\">Showing filtered results</span>"),
        toggle);
    assertTrue(toggle.contains("Click to show the full stack trace"), toggle);
    assertTrue(html.contains("'Showing filtered results' : 'Showing raw results'"), html);
  }

  /**
   * Exceptions registered before own code packages existed have no filtered stack trace, and one
   * that consists of own code frames only does not need a toggle: there is nothing to filter out.
   */
  @Test
  void showsTheFullStackTraceWithoutAToggleWhenThereIsNoFilteredOne() throws Exception {
    when(exceptionHashRowService.findById(42L)).thenReturn(exception());
    when(query.find(any(PagerParams.class), any()))
        .thenReturn(new PaginatedList<>(new Top(100), List.of(), 0));

    String html = getExceptionPageHtml();

    assertTrue(tag(html, "filtered-stack-trace").contains("hidden"), "filtered must be hidden");
    assertFalse(tag(html, "full-stack-trace").contains("hidden"), "full must be visible");
    assertFalse(html.contains("class=\"stack-toggle"), html);
    assertTrue(html.contains(">exception-stack</div>"));
  }

  /** The filtered trace equal to the full one: no toggle, the text is shown once. */
  @Test
  void showsNoToggleWhenTheFilteredStackTraceEqualsTheFullOne() throws Exception {
    ExceptionHashRow exception = exception();
    exception.setFilteredStackTraceExample(exception.getStackTraceExample());
    when(exceptionHashRowService.findById(42L)).thenReturn(exception);
    when(query.find(any(PagerParams.class), any()))
        .thenReturn(new PaginatedList<>(new Top(100), List.of(), 0));

    String html = getExceptionPageHtml();

    assertFalse(html.contains("class=\"stack-toggle"), html);
    assertFalse(tag(html, "filtered-stack-trace").contains("hidden"), "filtered must be visible");
    assertTrue(tag(html, "full-stack-trace").contains("hidden"), "full must be hidden");
    assertTrue(html.contains("<h3>Stack trace example</h3>"), html);
  }

  @Test
  void exceptionsPageLinksToOwnCodePackages() throws Exception {
    stubExceptionsPage(List.of(), List.of());

    String html =
        mockMvc
            .perform(get("/exceptions"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertTrue(html.contains("href=\"/own-code-packages\" class=\"right\""), html);
    assertTrue(html.contains(">Own code packages</a>"), html);
  }

  private String getExceptionPageHtml() throws Exception {
    return mockMvc
        .perform(get("/exception/42"))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  /**
   * @return the opening tag of the stack trace {@code <div>} with the given id
   */
  private static String tag(String html, String id) {
    Matcher tag = Pattern.compile("<div class=\"mono\" id=\"" + id + "\"[^>]*>").matcher(html);
    assertTrue(tag.find(), "no <div> with id " + id);
    return tag.group();
  }

  /**
   * @return the whole stack trace toggle {@code <button>} element
   */
  private static String toggleButton(String html) {
    Matcher button =
        Pattern.compile("<button[^>]*id=\"stack-trace-toggle\"[^>]*>.*?</button>", Pattern.DOTALL)
            .matcher(html);
    assertTrue(button.find(), "no stack trace toggle button");
    return button.group();
  }

  @Test
  void emptyInstancesKeepTheHintAndSkipSpanLookup() throws Exception {
    when(exceptionHashRowService.findById(42L)).thenReturn(exception());
    when(query.find(any(PagerParams.class), any()))
        .thenReturn(new PaginatedList<>(new Top(100), List.of(), 0));

    String html =
        mockMvc
            .perform(get("/exception/42"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertTrue(html.contains("No exception instances found within the selected timeframe."));
    verifyNoInteractions(spanRowService);
  }

  @Test
  void sortsExceptionsByOccurrenceCountInBothDirections() throws Exception {
    stubExceptionsPage(List.of(), List.of());

    String ascending =
        mockMvc
            .perform(get("/exceptions").param("sort", "count_asc"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String descending =
        mockMvc
            .perform(get("/exceptions").param("sort", "count_desc"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertTrue(ascending.indexOf(">3</td>") < ascending.indexOf(">8</td>"));
    assertTrue(descending.indexOf(">8</td>") < descending.indexOf(">3</td>"));
    assertTrue(ascending.contains("/exceptions?tf=30m&amp;sort=count_asc"));
    assertTrue(ascending.contains("href=\"/exceptions?tf=30m&amp;sort=count_desc\""));
  }

  @Test
  void trimsAffectedUsersAfterTenAndKeepsTheFullListInTheTooltip() throws Exception {
    List<AffectedString> users =
        IntStream.rangeClosed(1, 11)
            .mapToObj(i -> affectedString(1L, "user-%02d".formatted(i)))
            .toList();
    stubExceptionsPage(users, List.of());

    String html =
        mockMvc
            .perform(get("/exceptions"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    Matcher usersCell = Pattern.compile("<td title=\"([^\"]*)\">([^<]*)</td>").matcher(html);

    assertTrue(usersCell.find());
    assertTrue(usersCell.group(1).contains("user-11"));
    assertEquals(
        "user-01, user-02, user-03, user-04, user-05, user-06, user-07, user-08, user-09, user-10, ...",
        usersCell.group(2));
  }

  private void stubExceptionsPage(List<AffectedString> users, List<AffectedString> services) {
    ExceptionCount lowCount = exceptionCount(1L, 3L);
    ExceptionCount highCount = exceptionCount(2L, 8L);
    when(exceptionInstanceRowService.getExceptionCounts(anyLong()))
        .thenReturn(List.of(lowCount, highCount));
    when(exceptionInstanceRowService.getAffectedUsers(anyLong())).thenReturn(users);
    when(exceptionInstanceRowService.getAffectedServices(anyLong())).thenReturn(services);
    when(exceptionHashRowService.getByIds(any(Collection.class), any(Function.class)))
        .thenReturn(List.of(exception(1L, 1_700_000_000_000L), exception(2L, 1_700_000_000_001L)));
  }

  private static ExceptionCount exceptionCount(long exceptionId, long count) {
    ExceptionCount ret = new ExceptionCount();
    ret.setExceptionId(exceptionId);
    ret.setCount(count);
    return ret;
  }

  private static AffectedString affectedString(long exceptionId, String value) {
    AffectedString ret = new AffectedString();
    ret.setExceptionId(exceptionId);
    ret.setStr(value);
    return ret;
  }

  private static ExceptionHashRow exception() {
    return exception(42L, 1_700_000_000_000L);
  }

  private static ExceptionHashRow exception(long id, long lastSeenAt) {
    ExceptionHashRow ret = new ExceptionHashRow();
    ret.setId(id);
    ret.setLastSeenAt(lastSeenAt);
    ret.setMessageChainExample("exception-message");
    ret.setStackTraceExample("exception-stack");
    return ret;
  }

  private static ExceptionInstanceRow instance(String traceId, String spanId, String userId) {
    ExceptionInstanceRow ret = new ExceptionInstanceRow();
    ret.setSeenAt(1_700_000_000_000L);
    ret.setTraceId(traceId);
    ret.setSpanId(spanId);
    ret.setUserId(userId);
    ret.setServiceName("retained-service");
    ret.setServiceVersion("retained-version");
    ret.setAction("retained-action");
    return ret;
  }

  private static SpanRow span(String traceId, String id) {
    SpanRow ret = new SpanRow();
    ret.setId(id);
    ret.setTraceId(traceId);
    ret.setUserId("span-user");
    ret.setServiceName("span-service");
    ret.setServiceVersion("1.2.3");
    ret.setAction("span-action");
    ret.setIp("10.0.0.1");
    ret.setTenantId("tenant-1");
    ret.setNodeIp("node-ip-1");
    ret.setNodeName("node-1");
    return ret;
  }
}
