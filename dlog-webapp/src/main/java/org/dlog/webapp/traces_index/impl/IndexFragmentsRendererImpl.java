package org.dlog.webapp.traces_index.impl;

import com.google.common.base.Preconditions;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.traces_index.IndexFragmentsRenderer;
import org.dlog.webapp.traces_index.SpansListDto;
import org.springframework.context.ApplicationContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.web.servlet.support.RequestContext;
import org.springframework.web.servlet.view.AbstractTemplateView;
import org.thymeleaf.context.WebExpressionContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.context.webmvc.SpringWebMvcThymeleafRequestContext;
import org.thymeleaf.spring6.expression.ThymeleafEvaluationContext;
import org.thymeleaf.spring6.naming.SpringContextVariableNames;
import org.thymeleaf.web.IWebExchange;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

/**
 * Renders the fragments of the traces index page which the log-contents search streams to the page
 * while it runs, see {@link org.dlog.webapp.traces_index.LogSearchProgressRegistry}. The page
 * itself includes the same fragments, so a trace looks the same whether the page rendered it or the
 * search sent it.
 */
public class IndexFragmentsRendererImpl implements IndexFragmentsRenderer {

  /** Holds the name of the template which holds the fragments of the traces index page. */
  static final String FRAGMENTS_TEMPLATE = "traces-index-fragments";

  private static final String TRACE_ROW_FRAGMENT = "traceRow";
  private static final String SUMMARY_FRAGMENT = "summary";
  private static final String SUMMARY_CONTENT_FRAGMENT = "summaryContent";
  private static final String FOOTER_FRAGMENT = "footer";

  private final SpringTemplateEngine templateEngine;
  private final ServletContext servletContext;
  private final ApplicationContext applicationContext;
  private final JakartaServletWebApplication webApplication;

  public IndexFragmentsRendererImpl(
      SpringTemplateEngine templateEngine,
      ServletContext servletContext,
      ApplicationContext applicationContext) {
    Preconditions.checkNotNull(templateEngine, "templateEngine must not be null");
    Preconditions.checkNotNull(servletContext, "servletContext must not be null");
    Preconditions.checkNotNull(applicationContext, "applicationContext must not be null");
    this.templateEngine = templateEngine;
    this.servletContext = servletContext;
    this.applicationContext = applicationContext;
    webApplication = JakartaServletWebApplication.buildApplication(servletContext);
  }

  @Override
  public String renderTraceRow(
      SpanRow span,
      ZoneId timezone,
      boolean showNonRootSpans,
      HttpServletRequest request,
      HttpServletResponse response) {
    Preconditions.checkNotNull(span, "span must not be null");
    Map<String, Object> variables = new HashMap<>();
    variables.put("span", span);
    variables.put("tz", timezone);
    variables.put("showNonRootSpans", showNonRootSpans);
    return renderFragment(TRACE_ROW_FRAGMENT, variables, request, response);
  }

  @Override
  public String renderSummary(
      SpansListDto result,
      int scanLimit,
      String liveQuerySuffix,
      HttpServletRequest request,
      HttpServletResponse response) {
    Preconditions.checkNotNull(result, "result must not be null");
    Map<String, Object> variables = new HashMap<>();
    variables.put("result", result);
    variables.put("scanLimit", scanLimit);
    // Null when the page offers no live updates, which the template tells by the null
    variables.put("liveQuerySuffix", liveQuerySuffix);
    return renderFragment(SUMMARY_FRAGMENT, variables, request, response);
  }

  @Override
  public String renderSummaryContent(
      SpansListDto result,
      int scanLimit,
      HttpServletRequest request,
      HttpServletResponse response) {
    Preconditions.checkArgument(result != null, "result must not be null");
    Map<String, Object> variables = new HashMap<>();
    variables.put("result", result);
    variables.put("scanLimit", scanLimit);
    return renderFragment(SUMMARY_CONTENT_FRAGMENT, variables, request, response);
  }

  @Override
  public String renderFooter(
      SpansListDto result,
      String querySuffix,
      String nextSearchId,
      HttpServletRequest request,
      HttpServletResponse response) {
    Preconditions.checkNotNull(result, "result must not be null");
    Map<String, Object> variables = new HashMap<>();
    variables.put("result", result);
    variables.put("querySuffix", querySuffix == null ? "" : querySuffix);
    variables.put("nextSearchId", nextSearchId);
    return renderFragment(FOOTER_FRAGMENT, variables, request, response);
  }

  /**
   * Renders one fragment of the template of the fragments. The context of the rendering is the one
   * which the view of a page builds, so that the fragment resolves links the same way.
   */
  private String renderFragment(
      String fragment,
      Map<String, Object> variables,
      HttpServletRequest request,
      HttpServletResponse response) {
    Preconditions.checkNotNull(request, "request must not be null");
    Preconditions.checkNotNull(response, "response must not be null");
    IWebExchange webExchange = webApplication.buildExchange(request, response);
    Map<String, Object> model = new HashMap<>(variables);
    RequestContext requestContext = new RequestContext(request, response, servletContext, model);
    model.put(SpringContextVariableNames.SPRING_REQUEST_CONTEXT, requestContext);
    model.put(AbstractTemplateView.SPRING_MACRO_REQUEST_CONTEXT_ATTRIBUTE, requestContext);
    model.put(
        SpringContextVariableNames.THYMELEAF_REQUEST_CONTEXT,
        new SpringWebMvcThymeleafRequestContext(requestContext, request));
    model.put(
        ThymeleafEvaluationContext.THYMELEAF_EVALUATION_CONTEXT_CONTEXT_VARIABLE_NAME,
        new ThymeleafEvaluationContext(applicationContext, null));
    WebExpressionContext context =
        new WebExpressionContext(
            templateEngine.getConfiguration(), webExchange, LocaleContextHolder.getLocale(), model);
    return templateEngine.process(FRAGMENTS_TEMPLATE, Set.of(fragment), context);
  }
}
