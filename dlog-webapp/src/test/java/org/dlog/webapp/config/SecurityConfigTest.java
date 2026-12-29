package org.dlog.webapp.config;

import static org.dlog.webapp.MvcActions.asUser;
import static org.dlog.webapp.MvcActions.header;
import static org.dlog.webapp.MvcActions.inSession;
import static org.dlog.webapp.MvcActions.parameter;
import static org.dlog.webapp.MvcActions.withCsrf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.dlog.webapp.MvcActions;
import org.dlog.webapp.controllers.ExceptionsController;
import org.dlog.webapp.controllers.IndexController;
import org.dlog.webapp.controllers.MaintenanceRestController;
import org.dlog.webapp.controllers.MetricsController;
import org.dlog.webapp.controllers.OwnCodePackagesController;
import org.dlog.webapp.controllers.TraceController;
import org.dlog.webapp.controllers.TraceLogsController;
import org.dlog.webapp.security.DLogRoles;
import org.dlog.webapp.traces_index.LogSearchProgressRestController;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.access.annotation.Secured;
import org.springframework.security.config.Customizer;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.security.web.savedrequest.SavedRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.handler.HandlerMappingIntrospector;
import org.summerb.security.api.Roles;

/**
 * Verifies the real {@link SecurityConfig} filter chain: both {@code ROLE_ADMIN} and {@code
 * ROLE_DLOG} are allowed to access the WebUI, while regular users and anonymous requests are
 * rejected. Probe controller stands in for the actuator endpoints which are not registered in this
 * minimal context, but their paths are guarded by the same {@code requestMatchers} rules.
 */
class SecurityConfigTest {

  private static final List<String> ACTUATOR_PATHS =
      List.of("/actuator/env", "/actuator/scheduledtasks");

  private static final AnnotationConfigWebApplicationContext applicationContext =
      new AnnotationConfigWebApplicationContext();

  /**
   * This context emulates the database login profile, that is, form login over an in-memory user
   * store.
   */
  private static final AnnotationConfigWebApplicationContext formLoginApplicationContext =
      new AnnotationConfigWebApplicationContext();

  private static MvcActions mvc;

  private static MvcActions formLoginMvc;

  @BeforeAll
  static void setUpContext() {
    applicationContext.setServletContext(new MockServletContext());
    applicationContext.register(
        SecurityConfig.class, ProbeController.class, TestWebMvcConfig.class);
    applicationContext.refresh();

    formLoginApplicationContext.setServletContext(new MockServletContext());
    formLoginApplicationContext.register(
        SecurityConfig.class, FormLoginConfig.class, TestWebMvcConfig.class);
    formLoginApplicationContext.refresh();

    mvc = MvcActions.behindSecurity(applicationContext);
    formLoginMvc = MvcActions.behindSecurity(formLoginApplicationContext);
  }

  @AfterAll
  static void closeContexts() {
    applicationContext.close();
    formLoginApplicationContext.close();
  }

  @ParameterizedTest
  @ValueSource(strings = {"ADMIN", "DLOG"})
  void actuatorEndpointsAreAccessibleForAdminAndDlogRoles(String role) throws Exception {
    for (String actuatorPath : ACTUATOR_PATHS) {
      mvc.get(actuatorPath, asUser("probe-user", role));

      assertEquals(200, mvc.status(), actuatorPath);
    }
  }

  @Test
  void actuatorEndpointsAreForbiddenForRegularUsers() throws Exception {
    for (String actuatorPath : ACTUATOR_PATHS) {
      mvc.get(actuatorPath, asUser("probe-user", "USER"));

      assertEquals(403, mvc.status(), actuatorPath);
    }
  }

  @Test
  void actuatorEndpointsAreForbiddenForAnonymousRequests() throws Exception {
    for (String actuatorPath : ACTUATOR_PATHS) {
      mvc.get(actuatorPath);

      assertEquals(403, mvc.status(), actuatorPath);
    }
  }

  @Test
  void otherAuthenticatedEndpointsAreAccessibleForDlogRole() throws Exception {
    mvc.get("/probe/any-authenticated", asUser("probe-user", "DLOG"));

    assertEquals(200, mvc.status());
  }

  @Test
  void allWebUiControllersGrantAccessToBothAdminAndDlogRoles() {
    for (Class<?> controller :
        List.of(
            MaintenanceRestController.class,
            ExceptionsController.class,
            IndexController.class,
            LogSearchProgressRestController.class,
            MetricsController.class,
            OwnCodePackagesController.class,
            TraceController.class,
            TraceLogsController.class)) {
      Secured secured = controller.getAnnotation(Secured.class);
      assertNotNull(secured, controller.getSimpleName() + " has no @Secured annotation");
      List<String> roles = Arrays.asList(secured.value());
      assertTrue(
          roles.contains(Roles.ROLE_ADMIN),
          controller.getSimpleName() + " does not grant access to " + Roles.ROLE_ADMIN);
      assertTrue(
          roles.contains(DLogRoles.ROLE_DLOG),
          controller.getSimpleName() + " does not grant access to " + DLogRoles.ROLE_DLOG);
    }
  }

  // Request cache: redirects after a successful login must lead back to the page the user
  // actually asked for

  @Test
  void requestedPageIsCachedForRedirectAfterLogin() {
    RequestCache requestCache = new SecurityConfig().requestCache();
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/trace/g4YYcX43");
    request.setServletPath("/trace/g4YYcX43");
    request.addHeader("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
    MockHttpServletResponse response = new MockHttpServletResponse();

    requestCache.saveRequest(request, response);

    SavedRequest saved = requestCache.getRequest(request, response);
    assertNotNull(saved);
    assertEquals("http://localhost/trace/g4YYcX43?continue", saved.getRedirectUrl());
  }

  @Test
  void chromeDevToolsProbeRequestIsNeverCached() {
    RequestCache requestCache = new SecurityConfig().requestCache();
    MockHttpServletRequest request =
        new MockHttpServletRequest("GET", "/.well-known/appspecific/com.chrome.devtools.json");
    request.setServletPath("/.well-known/appspecific/com.chrome.devtools.json");
    request.addHeader("Accept", "*/*");
    MockHttpServletResponse response = new MockHttpServletResponse();

    requestCache.saveRequest(request, response);

    assertNull(requestCache.getRequest(request, response));
  }

  @Test
  void requestsIgnoredByTheDefaultMatcherAreStillNotCached() {
    RequestCache requestCache = new SecurityConfig().requestCache();
    MockHttpServletResponse response = new MockHttpServletResponse();

    MockHttpServletRequest post = new MockHttpServletRequest("POST", "/trace/g4YYcX43");
    post.setServletPath("/trace/g4YYcX43");
    post.addHeader("Accept", "text/html");
    requestCache.saveRequest(post, response);
    assertNull(requestCache.getRequest(post, response));

    MockHttpServletRequest favicon = new MockHttpServletRequest("GET", "/favicon.ico");
    favicon.setServletPath("/favicon.ico");
    favicon.addHeader("Accept", "text/html");
    requestCache.saveRequest(favicon, response);
    assertNull(requestCache.getRequest(favicon, response));

    MockHttpServletRequest xhr = new MockHttpServletRequest("GET", "/trace/g4YYcX43");
    xhr.setServletPath("/trace/g4YYcX43");
    xhr.addHeader("Accept", "text/html");
    xhr.addHeader("X-Requested-With", "XMLHttpRequest");
    requestCache.saveRequest(xhr, response);
    assertNull(requestCache.getRequest(xhr, response));

    MockHttpServletRequest json = new MockHttpServletRequest("GET", "/trace/g4YYcX43");
    json.setServletPath("/trace/g4YYcX43");
    json.addHeader("Accept", "application/json");
    requestCache.saveRequest(json, response);
    assertNull(requestCache.getRequest(json, response));
  }

  @Test
  void loginAfterChromeDevToolsProbeRedirectsToInitiallyRequestedPage() throws Exception {
    MockHttpSession session = new MockHttpSession();

    // Unauthenticated access to the trace page: it gets cached and login is requested
    formLoginMvc.get("/trace/g4YYcX43", inSession(session), header("Accept", "text/html"));
    assertEquals(302, formLoginMvc.status());
    assertEquals("http://localhost/login", formLoginMvc.redirectedUrl());

    // Chrome DevTools probe arrives while still unauthenticated: it must not replace the
    // cached trace page
    formLoginMvc.get(
        "/.well-known/appspecial/com.chrome.devtools.json",
        inSession(session),
        header("Accept", "*/*"));
    assertEquals(302, formLoginMvc.status());
    assertEquals("http://localhost/login", formLoginMvc.redirectedUrl());

    // After a successful login the user lands on the trace page, not on the probe URL
    formLoginMvc.post(
        "/login",
        inSession(session),
        parameter("username", "probe-user"),
        parameter("password", "password"),
        withCsrf());
    assertEquals(302, formLoginMvc.status());
    assertEquals("http://localhost/trace/g4YYcX43?continue", formLoginMvc.redirectedUrl());
  }

  /** Spring Security needs this bean to build {@code requestMatchers} based rules. */
  @Configuration(proxyBeanMethods = false)
  static class TestWebMvcConfig {
    @Bean
    static HandlerMappingIntrospector mvcHandlerMappingIntrospector() {
      return new HandlerMappingIntrospector();
    }
  }

  /** Emulates the active database login profile: form login over an in-memory user store. */
  @Configuration(proxyBeanMethods = false)
  static class FormLoginConfig {
    @Bean
    UserDetailsService userDetailsService() {
      return new InMemoryUserDetailsManager(
          User.withUsername("probe-user").password("{noop}password").roles("ADMIN").build());
    }

    @Bean
    LoginSecurityConfigurer formLoginConfigurer() {
      return http -> http.formLogin(Customizer.withDefaults());
    }
  }

  @RestController
  static class ProbeController {
    @GetMapping({"/actuator/env", "/actuator/scheduledtasks", "/probe/any-authenticated"})
    String probe() {
      return "ok";
    }
  }
}
