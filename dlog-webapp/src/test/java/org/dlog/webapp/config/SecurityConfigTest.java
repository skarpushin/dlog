package org.dlog.webapp.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import java.util.List;
import org.dlog.webapp.controllers.ActionsController;
import org.dlog.webapp.controllers.ExceptionsController;
import org.dlog.webapp.controllers.IndexController;
import org.dlog.webapp.controllers.MetricsController;
import org.dlog.webapp.controllers.OwnCodePackagesController;
import org.dlog.webapp.controllers.TraceLogsController;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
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

  /** Context emulating the database login profile: form login over an in-memory user store. */
  private static final AnnotationConfigWebApplicationContext formLoginApplicationContext =
      new AnnotationConfigWebApplicationContext();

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
  }

  @ParameterizedTest
  @ValueSource(strings = {"ADMIN", "DLOG"})
  void actuatorEndpointsAreAccessibleForAdminAndDlogRoles(String role) throws Exception {
    MockMvc mockMvc =
        MockMvcBuilders.webAppContextSetup(applicationContext).apply(springSecurity()).build();

    for (String actuatorPath : ACTUATOR_PATHS) {
      mockMvc
          .perform(get(actuatorPath).with(user("probe-user").roles(role)))
          .andExpect(status().isOk());
    }
  }

  @Test
  void actuatorEndpointsAreForbiddenForRegularUsers() throws Exception {
    MockMvc mockMvc =
        MockMvcBuilders.webAppContextSetup(applicationContext).apply(springSecurity()).build();

    for (String actuatorPath : ACTUATOR_PATHS) {
      mockMvc
          .perform(get(actuatorPath).with(user("probe-user").roles("USER")))
          .andExpect(status().isForbidden());
    }
  }

  @Test
  void actuatorEndpointsAreForbiddenForAnonymousRequests() throws Exception {
    MockMvc mockMvc =
        MockMvcBuilders.webAppContextSetup(applicationContext).apply(springSecurity()).build();

    for (String actuatorPath : ACTUATOR_PATHS) {
      mockMvc.perform(get(actuatorPath)).andExpect(status().isForbidden());
    }
  }

  @Test
  void otherAuthenticatedEndpointsAreAccessibleForDlogRole() throws Exception {
    MockMvc mockMvc =
        MockMvcBuilders.webAppContextSetup(applicationContext).apply(springSecurity()).build();

    mockMvc
        .perform(get("/probe/any-authenticated").with(user("probe-user").roles("DLOG")))
        .andExpect(status().isOk());
  }

  @Test
  void allWebUiControllersGrantAccessToBothAdminAndDlogRoles() {
    for (Class<?> controller :
        List.of(
            ActionsController.class,
            ExceptionsController.class,
            IndexController.class,
            MetricsController.class,
            OwnCodePackagesController.class,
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
    MockMvc mockMvc =
        MockMvcBuilders.webAppContextSetup(formLoginApplicationContext)
            .apply(springSecurity())
            .build();

    MockHttpSession session = new MockHttpSession();

    // Unauthenticated access to the trace page: it gets cached and login is requested
    mockMvc
        .perform(get("/trace/g4YYcX43").session(session).header("Accept", "text/html"))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("http://localhost/login"));

    // Chrome DevTools probe arrives while still unauthenticated: it must not replace the
    // cached trace page
    mockMvc
        .perform(
            get("/.well-known/appspecific/com.chrome.devtools.json")
                .session(session)
                .header("Accept", "*/*"))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("http://localhost/login"));

    // After a successful login the user lands on the trace page, not on the probe URL
    mockMvc
        .perform(
            post("/login")
                .session(session)
                .param("username", "probe-user")
                .param("password", "password")
                .with(csrf()))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("http://localhost/trace/g4YYcX43?continue"));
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
