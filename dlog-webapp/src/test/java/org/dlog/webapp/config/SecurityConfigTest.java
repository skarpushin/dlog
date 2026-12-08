package org.dlog.webapp.config;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import java.util.List;
import org.dlog.webapp.controllers.ActionsController;
import org.dlog.webapp.controllers.ExceptionsController;
import org.dlog.webapp.controllers.IndexController;
import org.dlog.webapp.controllers.MetricsController;
import org.dlog.webapp.controllers.TraceLogsController;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.access.annotation.Secured;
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

  @BeforeAll
  static void setUpContext() {
    applicationContext.setServletContext(new MockServletContext());
    applicationContext.register(
        SecurityConfig.class, ProbeController.class, TestWebMvcConfig.class);
    applicationContext.refresh();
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

  /** Spring Security needs this bean to build {@code requestMatchers} based rules. */
  @Configuration(proxyBeanMethods = false)
  static class TestWebMvcConfig {
    @Bean
    static HandlerMappingIntrospector mvcHandlerMappingIntrospector() {
      return new HandlerMappingIntrospector();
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
