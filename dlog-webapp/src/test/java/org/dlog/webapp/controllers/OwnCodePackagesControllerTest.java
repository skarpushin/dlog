package org.dlog.webapp.controllers;

import static org.dlog.webapp.MvcActions.asUser;
import static org.dlog.webapp.MvcActions.parameter;
import static org.dlog.webapp.MvcActions.withCsrf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Locale;
import org.dlog.webapp.MvcActions;
import org.dlog.webapp.config.CommonBeansConfig;
import org.dlog.webapp.config.SecurityConfig;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.handler.HandlerMappingIntrospector;
import org.summerb.validation.ValidationException;
import org.summerb.validation.errors.MustMatchPattern;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

/**
 * Verifies the own code packages page behind the real {@link SecurityConfig} filter chain, where
 * the form is CSRF protected and both WebUI roles may use it, as on every other page. The messages
 * come from the application's {@link CommonBeansConfig}; the settings component is mocked, and how
 * the set is stored, validated and cached is covered by {@code OwnCodePackagesTest}, {@code
 * OwnCodePackageRowValidationTest} and {@code OwnCodePackagesIntegrationTest}.
 */
class OwnCodePackagesControllerTest {

  private static final OwnCodePackages ownCodePackages = mock(OwnCodePackages.class);

  private static final AnnotationConfigWebApplicationContext applicationContext =
      new AnnotationConfigWebApplicationContext();

  private static MvcActions mvc;

  @BeforeAll
  static void setUpContext() {
    applicationContext.setServletContext(new MockServletContext());
    applicationContext.register(
        SecurityConfig.class, ControllerTestConfig.class, CommonBeansConfig.class);
    applicationContext.refresh();

    mvc = MvcActions.behindSecurity(applicationContext);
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
    when(ownCodePackages.getBasePackages()).thenReturn(List.of("com.acme.", "org.example."));

    String html = mvc.get("/own-code-packages", asUser("probe-user", "DLOG")).body();

    assertEquals(200, mvc.status());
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
    when(ownCodePackages.getBasePackages()).thenReturn(List.of("com.acme."));

    String html =
        mvc.get("/own-code-packages", parameter("saved", "true"), asUser("probe-user", "ADMIN"))
            .body();

    assertEquals(200, mvc.status());
    assertTrue(html.contains("Saved."), html);
    assertTrue(html.contains(">com.acme.</textarea>"), html);
  }

  @Test
  void savingReplacesTheWholeSetAndRedirects() throws Exception {
    mvc.post(
        "/own-code-packages",
        asUser("probe-user", "DLOG"),
        withCsrf(),
        parameter("packages", "com.acme\n\norg.example.\ncom.acme."));

    assertEquals(302, mvc.status());
    assertEquals("/own-code-packages?saved=true", mvc.redirectedUrl());
    verify(ownCodePackages).replace(List.of("com.acme.", "org.example."));
  }

  @Test
  void savingEmptyTextClearsTheSet() throws Exception {
    mvc.post("/own-code-packages", asUser("probe-user", "ADMIN"), withCsrf());

    assertEquals(302, mvc.status());
    verify(ownCodePackages).replace(List.of());
  }

  @Test
  void rejectedPackagesAreReportedTogetherWithTheEnteredText() throws Exception {
    doThrow(
            new ValidationException(
                new MustMatchPattern("basePackage", MustMatchPattern.MESSAGE_CODE)))
        .when(ownCodePackages)
        .replace(List.of("com.acme.", "com..x."));

    String html =
        mvc.post(
                "/own-code-packages",
                asUser("probe-user", "ADMIN"),
                withCsrf(),
                parameter("packages", "com.acme\ncom..x"))
            .body();

    // The reason is the localized message of the validation error
    String reason =
        applicationContext.getMessage(MustMatchPattern.MESSAGE_CODE, null, Locale.getDefault());
    assertEquals(200, mvc.status());
    assertTrue(html.contains("<p class=\"status-error\">" + reason + "</p>"), html);
    assertTrue(html.contains(">com.acme\ncom..x</textarea>"), html);
  }

  @Test
  void postWithoutCsrfTokenIsForbidden() throws Exception {
    mvc.post(
        "/own-code-packages", asUser("probe-user", "ADMIN"), parameter("packages", "com.acme."));

    assertEquals(403, mvc.status());
    verify(ownCodePackages, never()).replace(any());
  }

  @Test
  void pageIsForbiddenForOtherRolesAndForAnonymousRequests() throws Exception {
    mvc.get("/own-code-packages", asUser("probe-user", "USER"));
    assertEquals(403, mvc.status());

    mvc.get("/own-code-packages");
    assertEquals(403, mvc.status());

    mvc.post(
        "/own-code-packages",
        asUser("probe-user", "USER"),
        withCsrf(),
        parameter("packages", "com.acme."));
    assertEquals(403, mvc.status());

    verify(ownCodePackages, never()).replace(any());
  }

  @Configuration(proxyBeanMethods = false)
  static class ControllerTestConfig {

    @Bean
    OwnCodePackagesController ownCodePackagesController(MessageSource messageSource) {
      return new OwnCodePackagesController(ownCodePackages, messageSource);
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

    /**
     * Registers the same bean as {@link SecurityConfigTest}, which explains why Spring Security
     * needs it.
     */
    @Bean
    static HandlerMappingIntrospector mvcHandlerMappingIntrospector() {
      return new HandlerMappingIntrospector();
    }
  }
}
