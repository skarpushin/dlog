package org.dlog.webapp.controllers;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.easycrud.query.OrderByBuilder;
import org.summerb.easycrud.query.Query;
import org.summerb.methodCapturers.PropertyNameResolver;
import org.summerb.methodCapturers.SerializableFunction;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

/**
 * The trace page (shared by the trace and the span URLs) renders the events the server enriched: it
 * loads them from the events endpoint and shows the filtered stack trace the server attached to an
 * exception, carrying no logic of its own.
 */
class IndexControllerTest {
  private MockMvc mockMvc;

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    SpanRowService spanRowService = mock(SpanRowService.class);
    PropertyNameResolver<SpanRow> resolver = mock(PropertyNameResolver.class);
    when(resolver.resolve(any())).thenReturn("started_at");
    when(spanRowService.orderBy(any(SerializableFunction.class)))
        .thenAnswer(inv -> new OrderByBuilder<>(resolver, inv.getArgument(0)));
    Query<String, SpanRow> query = mock(Query.class, Mockito.RETURNS_SELF);
    when(spanRowService.query()).thenReturn(query);
    when(query.findAll(any(OrderBy[].class))).thenReturn(List.of());
    SpanRow span = new SpanRow();
    span.setId("span-1");
    span.setTraceId("trace-1");
    when(spanRowService.findById("span-1")).thenReturn(span);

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
                new IndexController(spanRowService, mock(LogLinesIoService.class)))
            .setControllerAdvice(new BaseControllerAdvice())
            .setViewResolvers(viewResolver)
            .build();
  }

  @Test
  void tracePageRendersTheEventsEndpoint() throws Exception {
    assertRendersTheEventsEndpoint(get("/trace/trace-1"));
  }

  @Test
  void spanPageRendersTheEventsEndpoint() throws Exception {
    assertRendersTheEventsEndpoint(get("/span/span-1"));
  }

  private void assertRendersTheEventsEndpoint(RequestBuilder request) throws Exception {
    String html =
        mockMvc
            .perform(request)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    assertTrue(html.contains("'/api/trace/' + encodeURIComponent(traceId) + '/events'"), html);
    assertTrue(html.contains("exception.filteredStackTrace"), html);
    // the toggle of a stack trace names the state it shows
    assertTrue(
        html.contains("filtered ? 'Showing filtered results' : 'Showing raw results'"), html);
  }
}
