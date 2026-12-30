package org.dlog.webapp;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

import com.google.gson.Gson;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Consumer;
import org.dlog.webapp.controllers.BaseControllerAdvice;
import org.dlog.webapp.controllers.ExceptionLoggingControllerAdvice;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.GsonHttpMessageConverter;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.servlet.ViewResolver;
import org.springframework.web.util.WebUtils;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

/**
 * Sends the requests of the WebUI tests. It is the only place that talks to MockMvc, so a test only
 * states its requests, with the details built by this class, and reads the answer to the last
 * request through {@link #status()}, {@link #body()}, {@link #redirectedUrl()} and {@link
 * #header(String)}.
 */
public final class MvcActions {
  private final MockMvc mockMvc;
  private MockHttpServletResponse response;

  private MvcActions(MockMvc mockMvc) {
    this.mockMvc = mockMvc;
  }

  /** Sends requests to the given controllers alone, with the advices of the WebUI. */
  public static MvcActions standalone(Object... controllers) {
    return new MvcActions(build(controllers, null, null));
  }

  /**
   * Sends requests to the given controllers alone like {@link #standalone(Object...)}, with JSON
   * written by the given Gson. The WebUI writes its JSON with Gson, which a test of an answer which
   * is JSON must meet: MockMvc alone writes JSON with Jackson.
   */
  public static MvcActions standalone(Gson gson, Object... controllers) {
    return new MvcActions(build(controllers, null, gson));
  }

  /**
   * Sends requests to the given controllers alone, with the advices of the WebUI and the templates
   * of the WebUI, so that a response carries the page a user would see.
   */
  public static MvcActions renderingPages(Object... controllers) {
    return new MvcActions(build(controllers, thymeleafViewResolver(), null));
  }

  /**
   * Sends requests to the beans of the given application context through its Spring Security filter
   * chain.
   */
  public static MvcActions behindSecurity(WebApplicationContext context) {
    return new MvcActions(
        MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build());
  }

  private static MockMvc build(Object[] controllers, ViewResolver viewResolver, Gson gson) {
    StandaloneMockMvcBuilder builder =
        MockMvcBuilders.standaloneSetup(controllers)
            .setControllerAdvice(
                new BaseControllerAdvice(), new ExceptionLoggingControllerAdvice());
    if (viewResolver != null) {
      builder.setViewResolvers(viewResolver);
    }
    if (gson != null) {
      builder.setMessageConverters(
          new ByteArrayHttpMessageConverter(),
          new StringHttpMessageConverter(StandardCharsets.UTF_8),
          new GsonHttpMessageConverter(gson));
    }
    return builder.build();
  }

  private static ViewResolver thymeleafViewResolver() {
    ClassLoaderTemplateResolver templateResolver = new ClassLoaderTemplateResolver();
    templateResolver.setPrefix("templates/");
    templateResolver.setSuffix(".html");
    templateResolver.setTemplateMode(TemplateMode.HTML);
    templateResolver.setCharacterEncoding("UTF-8");
    SpringTemplateEngine templateEngine = new SpringTemplateEngine();
    templateEngine.setTemplateResolver(templateResolver);

    ThymeleafViewResolver viewResolver = new ThymeleafViewResolver();
    viewResolver.setTemplateEngine(templateEngine);
    viewResolver.setCharacterEncoding("UTF-8");
    return viewResolver;
  }

  /** Sends the request as a user who has the given roles. */
  public static RequestDetail asUser(String name, String... roles) {
    return new RequestDetail(request -> request.with(user(name).roles(roles)));
  }

  /**
   * Returns the page at the given path as a user who has the given roles sees it. The controllers
   * learn the user from the current thread, which is authenticated as that user only while the
   * request runs, so the method serves controllers which stand alone, without a security filter
   * chain; behind one {@link #asUser(String, String...)} reaches them through the chain.
   */
  public String pageOfUser(String path, String... roles) throws Exception {
    String[] authorities = Arrays.stream(roles).map(role -> "ROLE_" + role).toArray(String[]::new);
    SecurityContextHolder.getContext()
        .setAuthentication(new TestingAuthenticationToken("probe-user", "password", authorities));
    try {
      return get(path).body();
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  /** Adds a valid CSRF token to the request. */
  public static RequestDetail withCsrf() {
    return new RequestDetail(request -> request.with(csrf()));
  }

  /** Sends the request inside the given session. */
  public static RequestDetail inSession(MockHttpSession session) {
    return new RequestDetail(request -> request.session(session));
  }

  /** Adds a header to the request. */
  public static RequestDetail header(String name, String value) {
    return new RequestDetail(request -> request.header(name, value));
  }

  /** Adds a parameter to the request. */
  public static RequestDetail parameter(String name, String... values) {
    return new RequestDetail(request -> request.param(name, values));
  }

  /** Adds cookies to the request. */
  public static RequestDetail cookie(Cookie... cookies) {
    return new RequestDetail(request -> request.cookie(cookies));
  }

  /** Performs a GET request to the given path. */
  public MvcActions get(String path, RequestDetail... details) throws Exception {
    return send(MockMvcRequestBuilders.get(path), details);
  }

  /** Performs a POST request to the given path. */
  public MvcActions post(String path, RequestDetail... details) throws Exception {
    return send(MockMvcRequestBuilders.post(path), details);
  }

  /** Performs a DELETE request to the given path. */
  public MvcActions delete(String path, RequestDetail... details) throws Exception {
    return send(MockMvcRequestBuilders.delete(path), details);
  }

  /**
   * Opens the server-sent events stream served at the given path and returns it, open. The request
   * stays pending until the stream ends.
   */
  public EventStream openEventStream(String path, RequestDetail... details) throws Exception {
    MvcResult result =
        mockMvc
            .perform(withDetails(MockMvcRequestBuilders.get(path), details))
            .andExpect(request().asyncStarted())
            .andReturn();
    return new EventStream(result);
  }

  private MvcActions send(MockHttpServletRequestBuilder builder, RequestDetail[] details)
      throws Exception {
    response = mockMvc.perform(withDetails(builder, details)).andReturn().getResponse();
    return this;
  }

  private static MockHttpServletRequestBuilder withDetails(
      MockHttpServletRequestBuilder builder, RequestDetail[] details) {
    for (RequestDetail detail : details) {
      detail.applyTo(builder);
    }
    return builder;
  }

  /** Returns the status of the answer to the last request. */
  public int status() {
    return response.getStatus();
  }

  /**
   * Returns the body of the answer to the last request as UTF-8 text.
   *
   * @throws IOException when the body cannot be read with that charset
   */
  public String body() throws IOException {
    return response.getContentAsString(StandardCharsets.UTF_8);
  }

  /**
   * Returns the location the answer to the last request redirects to.
   *
   * @return the value of the {@code Location} header, or {@code null} when the answer is not a
   *     redirect
   */
  public String redirectedUrl() {
    return response.getRedirectedUrl();
  }

  /** Returns the value of the given header in the answer to the last request. */
  public String header(String name) {
    return response.getHeader(name);
  }

  /** A server-sent events stream which the test holds open. */
  public static final class EventStream {
    private final MvcResult result;

    private EventStream(MvcResult result) {
      this.result = result;
    }

    /** Returns the value of the given header of the stream. */
    public String header(String name) {
      return result.getResponse().getHeader(name);
    }

    /**
     * Returns everything the server wrote to the stream so far.
     *
     * @throws IOException when the stream cannot be read as UTF-8 text
     */
    public String events() throws IOException {
      return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    /**
     * Does what the servlet container does when the browser which reads the stream goes away:
     * reports the broken connection to the stream and completes the request.
     */
    public void browserGoesAway() throws Exception {
      MockHttpServletRequest request =
          WebUtils.getNativeRequest(result.getRequest(), MockHttpServletRequest.class);
      AsyncContext asyncContext = request.getAsyncContext();
      AsyncEvent connectionBroken =
          new AsyncEvent(
              asyncContext, request, result.getResponse(), new IOException("Connection reset"));
      for (AsyncListener listener : ((MockAsyncContext) asyncContext).getListeners()) {
        listener.onError(connectionBroken);
      }
      asyncContext.complete();
    }

    /**
     * Tells whether the stream ended: the server completed the request, or completed its emitter,
     * whose answer the test never dispatches.
     */
    public boolean isEnded() {
      return !result.getRequest().isAsyncStarted()
          || WebAsyncUtils.getAsyncManager(result.getRequest()).hasConcurrentResult();
    }
  }

  /** One detail of a request, built by the static methods of {@link MvcActions}. */
  public static final class RequestDetail {
    private final Consumer<MockHttpServletRequestBuilder> applier;

    private RequestDetail(Consumer<MockHttpServletRequestBuilder> applier) {
      this.applier = applier;
    }

    private void applyTo(MockHttpServletRequestBuilder request) {
      applier.accept(request);
    }
  }
}
