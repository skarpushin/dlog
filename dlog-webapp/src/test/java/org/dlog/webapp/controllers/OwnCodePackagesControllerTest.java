package org.dlog.webapp.controllers;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.dlog.webapp.config.SecurityConfig;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.handler.HandlerMappingIntrospector;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

/**
 * The own code packages page behind the real {@link SecurityConfig} filter chain: the form is CSRF
 * protected and both WebUI roles may use it, like on every other page. The settings component is
 * mocked; how the set is stored and cached is covered by {@code OwnCodePackagesTest}.
 */
class OwnCodePackagesControllerTest {

  private static final OwnCodePackages ownCodePackages = mock(OwnCodePackages.class);

  private static final AnnotationConfigWebApplicationContext applicationContext =
      new AnnotationConfigWebApplicationContext();

  private static MockMvc mockMvc;

  @BeforeAll
  static void setUpContext() {
    applicationContext.setServletContext(new MockServletContext());
    applicationContext.register(SecurityConfig.class, ControllerTestConfig.class);
    applicationContext.refresh();

    mockMvc =
        MockMvcBuilders.webAppContextSetup(applicationContext).apply(springSecurity()).build();
  }

  @BeforeEach
  void resetSettings() {
    reset(ownCodePackages);
  }

  @AfterAll
  static void closeContext() {
    applicationContext.close();
  }

  @Test
  void pageShowsTheConfiguredPackagesInACsrfProtectedForm() throws Exception {
    when(ownCodePackages.get()).thenReturn(List.of("com.acme.", "org.example."));

    String html =
        mockMvc
            .perform(get("/own-code-packages").with(user("probe-user").roles("DLOG")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertTrue(
        html.contains(
            "<textarea name=\"packages\" rows=\"10\" spellcheck=\"false\">com.acme.\norg.example.</textarea>"),
        html);
    // Without the token the filter chain would reject the POST
    assertTrue(html.contains("name=\"_csrf\""), html);
    assertFalse(html.contains("Saved."));
  }

  @Test
  void savedIsShownAfterTheRedirectFollowingASave() throws Exception {
    when(ownCodePackages.get()).thenReturn(List.of("com.acme."));

    String html =
        mockMvc
            .perform(
                get("/own-code-packages")
                    .param("saved", "true")
                    .with(user("probe-user").roles("ADMIN")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertTrue(html.contains("Saved."), html);
    assertTrue(html.contains(">com.acme.</textarea>"), html);
  }

  @Test
  void savingReplacesTheWholeSetAndRedirects() throws Exception {
    mockMvc
        .perform(
            post("/own-code-packages")
                .with(user("probe-user").roles("DLOG"))
                .with(csrf())
                .param("packages", "com.acme\n\norg.example.\ncom.acme."))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("/own-code-packages?saved=true"));

    verify(ownCodePackages).replace(List.of("com.acme.", "org.example."));
  }

  @Test
  void savingEmptyTextClearsTheSet() throws Exception {
    mockMvc
        .perform(post("/own-code-packages").with(user("probe-user").roles("ADMIN")).with(csrf()))
        .andExpect(status().is3xxRedirection());

    verify(ownCodePackages).replace(List.of());
  }

  @Test
  void invalidPackageIsReportedAndNothingIsSaved() throws Exception {
    String html =
        mockMvc
            .perform(
                post("/own-code-packages")
                    .with(user("probe-user").roles("ADMIN"))
                    .with(csrf())
                    .param("packages", "com.acme\ncom..x"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // Thymeleaf escapes the quotes of the message in text content
    assertTrue(html.contains("Not a valid package: &#39;com..x&#39;"), html);
    assertTrue(html.contains(">com.acme\ncom..x</textarea>"), html);
    verify(ownCodePackages, never()).replace(any());
  }

  @Test
  void postWithoutCsrfTokenIsForbidden() throws Exception {
    mockMvc
        .perform(
            post("/own-code-packages")
                .with(user("probe-user").roles("ADMIN"))
                .param("packages", "com.acme."))
        .andExpect(status().isForbidden());

    verify(ownCodePackages, never()).replace(any());
  }

  @Test
  void pageIsForbiddenForOtherRolesAndForAnonymousRequests() throws Exception {
    mockMvc
        .perform(get("/own-code-packages").with(user("probe-user").roles("USER")))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/own-code-packages")).andExpect(status().isForbidden());
    mockMvc
        .perform(
            post("/own-code-packages")
                .with(user("probe-user").roles("USER"))
                .with(csrf())
                .param("packages", "com.acme."))
        .andExpect(status().isForbidden());

    verify(ownCodePackages, never()).replace(any());
  }

  @Configuration(proxyBeanMethods = false)
  static class ControllerTestConfig {

    @Bean
    OwnCodePackagesController ownCodePackagesController() {
      return new OwnCodePackagesController(ownCodePackages);
    }

    @Bean
    BaseControllerAdvice baseControllerAdvice() {
      return new BaseControllerAdvice();
    }

    @Bean
    SpringTemplateEngine templateEngine() {
      ClassLoaderTemplateResolver templateResolver = new ClassLoaderTemplateResolver();
      templateResolver.setPrefix("templates/");
      templateResolver.setSuffix(".html");
      templateResolver.setTemplateMode(TemplateMode.HTML);
      templateResolver.setCacheable(false);
      SpringTemplateEngine ret = new SpringTemplateEngine();
      ret.setTemplateResolver(templateResolver);
      return ret;
    }

    @Bean
    ThymeleafViewResolver viewResolver(SpringTemplateEngine templateEngine) {
      ThymeleafViewResolver ret = new ThymeleafViewResolver();
      ret.setTemplateEngine(templateEngine);
      return ret;
    }

    /** Spring Security needs this bean to build {@code requestMatchers} based rules. */
    @Bean
    static HandlerMappingIntrospector mvcHandlerMappingIntrospector() {
      return new HandlerMappingIntrospector();
    }
  }
}
