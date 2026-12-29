package org.dlog.webapp.controllers;

import static org.dlog.webapp.MvcActions.asUser;
import static org.dlog.webapp.MvcActions.parameter;
import static org.dlog.webapp.MvcActions.withCsrf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Locale;
import org.dlog.webapp.MenuLinks;
import org.dlog.webapp.MvcActions;
import org.dlog.webapp.config.CommonBeansConfig;
import org.dlog.webapp.config.SecurityConfig;
import org.dlog.webapp.controllers.IngestionCredentialsController.Done;
import org.dlog.webapp.db.dao.IngestionCredentialRowService;
import org.dlog.webapp.db.rows.IngestionCredentialRow;
import org.dlog.webapp.inbound.via_own_server.IngestionCredentials;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.summerb.easycrud.exceptions.EntityNotFoundException;
import org.summerb.validation.ValidationException;
import org.summerb.validation.errors.DuplicateRecord;
import org.summerb.validation.errors.MustHaveText;

/**
 * Verifies the ingestion credentials page behind the real {@link SecurityConfig} filter chain,
 * where every form is CSRF protected and only the users who may configure the WebUI may use it. The
 * credentials service is mocked, and how a credential is stored, validated and verified is covered
 * by {@code IngestionCredentialsIntegrationTest}.
 */
class IngestionCredentialsControllerTest {

  private static final IngestionCredentials ingestionCredentials = mock(IngestionCredentials.class);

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
  void resetCredentials() {
    reset(ingestionCredentials);
  }

  @AfterAll
  static void closeContext() {
    applicationContext.close();
  }

  @Test
  void pageListsTheCredentialsInCsrfProtectedForms() throws Exception {
    when(ingestionCredentials.findAll())
        .thenReturn(List.of(credential(7L, "client"), credential(8L, "billing")));

    String html = mvc.get("/ingestion-credentials", asUser("probe-user", "DLOG_CONFIGURE")).body();

    assertEquals(200, mvc.status());
    assertTrue(html.contains("<td>client</td>"), html);
    assertTrue(html.contains("<td>billing</td>"), html);
    assertTrue(html.contains("action=\"/ingestion-credentials/7/password\""), html);
    assertTrue(html.contains("action=\"/ingestion-credentials/7/delete\""), html);
    assertTrue(html.contains("action=\"/ingestion-credentials\""), html);
    // Without the token the filter chain would reject every POST
    assertTrue(html.contains("name=\"_csrf\""), html);
    assertFalse(html.contains("Added."));
  }

  @Test
  void pageWithoutCredentialsSaysThatNoClientCanSubmitLogs() throws Exception {
    when(ingestionCredentials.findAll()).thenReturn(List.of());

    String html = mvc.get("/ingestion-credentials", asUser("probe-user", "ADMIN")).body();

    assertEquals(200, mvc.status());
    assertTrue(html.contains("No application can submit logs until you add one."), html);
  }

  @ParameterizedTest
  @EnumSource(Done.class)
  void lastChangeIsReportedAfterTheRedirectWhichFollowsIt(Done done) throws Exception {
    String html =
        mvc.get(
                "/ingestion-credentials",
                parameter("done", done.name()),
                asUser("probe-user", "ADMIN"))
            .body();

    assertEquals(200, mvc.status());
    assertTrue(html.contains("<p class=\"status-done\">" + done.getMessage() + "</p>"), html);
  }

  @Test
  void addingACredentialStoresItAndRedirects() throws Exception {
    mvc.post(
        "/ingestion-credentials",
        asUser("probe-user", "DLOG_CONFIGURE"),
        withCsrf(),
        parameter("username", "client"),
        parameter("password", "123"));

    assertEquals(302, mvc.status());
    assertEquals("/ingestion-credentials?done=ADDED", mvc.redirectedUrl());
    verify(ingestionCredentials).add("client", "123");
  }

  @Test
  void rejectedCredentialIsReportedTogetherWithTheEnteredUsername() throws Exception {
    doThrow(new ValidationException(new DuplicateRecord("username")))
        .when(ingestionCredentials)
        .add("client", "pw");

    String html =
        mvc.post(
                "/ingestion-credentials",
                asUser("probe-user", "ADMIN"),
                withCsrf(),
                parameter("username", "client"),
                parameter("password", "pw"))
            .body();

    // The reason is the localized message of the validation error
    String reason =
        applicationContext.getMessage(DuplicateRecord.MESSAGE_CODE, null, Locale.getDefault());
    assertEquals(200, mvc.status());
    assertTrue(html.contains("<p class=\"status-error\">" + reason + "</p>"), html);
    assertTrue(html.contains("value=\"client\""), html);
  }

  @Test
  void changingThePasswordStoresItAndRedirects() throws Exception {
    mvc.post(
        "/ingestion-credentials/7/password",
        asUser("probe-user", "ADMIN"),
        withCsrf(),
        parameter("password", "new-secret"));

    assertEquals(302, mvc.status());
    assertEquals("/ingestion-credentials?done=PASSWORD_CHANGED", mvc.redirectedUrl());
    verify(ingestionCredentials).changePassword(7L, "new-secret");
  }

  @Test
  void rejectedPasswordIsReportedAndNothingIsChanged() throws Exception {
    doThrow(new ValidationException(new MustHaveText("password")))
        .when(ingestionCredentials)
        .changePassword(7L, "");

    String html =
        mvc.post(
                "/ingestion-credentials/7/password",
                asUser("probe-user", "ADMIN"),
                withCsrf(),
                parameter("password", ""))
            .body();

    String reason =
        applicationContext.getMessage(MustHaveText.MESSAGE_CODE, null, Locale.getDefault());
    assertEquals(200, mvc.status());
    assertTrue(html.contains("<p class=\"status-error\">" + reason + "</p>"), html);
  }

  @Test
  void deletingACredentialDeletesItAndRedirects() throws Exception {
    mvc.post("/ingestion-credentials/7/delete", asUser("probe-user", "ADMIN"), withCsrf());

    assertEquals(302, mvc.status());
    assertEquals("/ingestion-credentials?done=DELETED", mvc.redirectedUrl());
    verify(ingestionCredentials).delete(7L);
  }

  @Test
  void deletionOfACredentialWhichIsGoneIsReportedOnThePage() throws Exception {
    doThrow(new EntityNotFoundException(IngestionCredentialRowService.TERM, 7L))
        .when(ingestionCredentials)
        .delete(7L);

    String html =
        mvc.post("/ingestion-credentials/7/delete", asUser("probe-user", "ADMIN"), withCsrf())
            .body();

    assertEquals(200, mvc.status());
    assertTrue(html.contains("The credential does not exist anymore."), html);
  }

  @Test
  void postWithoutCsrfTokenIsForbidden() throws Exception {
    mvc.post(
        "/ingestion-credentials",
        asUser("probe-user", "ADMIN"),
        parameter("username", "client"),
        parameter("password", "123"));

    assertEquals(403, mvc.status());
    verify(ingestionCredentials, never()).add(any(), any());
  }

  @Test
  void menuOffersOnlyThePagesWhichTheUserMayOpen() throws Exception {
    when(ingestionCredentials.findAll()).thenReturn(List.of());

    // A user who may only configure sees the Credentials page and no page which reads
    String pageOfConfigurer =
        mvc.get("/ingestion-credentials", asUser("probe-user", "DLOG_CONFIGURE")).body();
    MenuLinks.assertLinksTo(pageOfConfigurer, List.of("/ingestion-credentials"));
    MenuLinks.assertLinksToNoneOf(pageOfConfigurer, MenuLinks.READING_PAGES);

    // A user who may read as well sees every page the page links to
    String pageOfReaderAndConfigurer =
        mvc.get("/ingestion-credentials", asUser("probe-user", "DLOG_READ", "DLOG_CONFIGURE"))
            .body();
    MenuLinks.assertLinksTo(pageOfReaderAndConfigurer, List.of("/ingestion-credentials"));
    MenuLinks.assertLinksTo(pageOfReaderAndConfigurer, MenuLinks.READING_PAGES);
  }

  @Test
  void pageIsForbiddenForOtherRolesAndForAnonymousRequests() throws Exception {
    mvc.get("/ingestion-credentials", asUser("probe-user", "USER"));
    assertEquals(403, mvc.status());

    mvc.get("/ingestion-credentials");
    assertEquals(403, mvc.status());

    mvc.post(
        "/ingestion-credentials",
        asUser("probe-user", "USER"),
        withCsrf(),
        parameter("username", "client"),
        parameter("password", "123"));
    assertEquals(403, mvc.status());

    verify(ingestionCredentials, never()).add(any(), any());
  }

  @Test
  void pageIsForbiddenForUsersWhoMayOnlyRead() throws Exception {
    mvc.get("/ingestion-credentials", asUser("probe-user", "DLOG_READ"));
    assertEquals(403, mvc.status());

    mvc.post(
        "/ingestion-credentials",
        asUser("probe-user", "DLOG_READ"),
        withCsrf(),
        parameter("username", "client"),
        parameter("password", "123"));
    assertEquals(403, mvc.status());

    mvc.post(
        "/ingestion-credentials/7/password",
        asUser("probe-user", "DLOG_READ"),
        withCsrf(),
        parameter("password", "new-secret"));
    assertEquals(403, mvc.status());

    mvc.post("/ingestion-credentials/7/delete", asUser("probe-user", "DLOG_READ"), withCsrf());
    assertEquals(403, mvc.status());

    verify(ingestionCredentials, never()).add(any(), any());
    verify(ingestionCredentials, never()).changePassword(anyLong(), any());
    verify(ingestionCredentials, never()).delete(anyLong());
  }

  private static IngestionCredentialRow credential(long id, String username) {
    IngestionCredentialRow ret = new IngestionCredentialRow();
    ret.setId(id);
    ret.setUsername(username);
    return ret;
  }

  /** Registers the controller under test with the mocked credentials service it gets. */
  @Configuration(proxyBeanMethods = false)
  static class ControllerTestConfig extends WebUiTestConfig {

    @Bean
    IngestionCredentialsController ingestionCredentialsController(
        IngestionCredentials ingestionCredentials, MessageSource messageSource) {
      return new IngestionCredentialsController(ingestionCredentials, messageSource);
    }

    @Bean
    IngestionCredentials ingestionCredentials() {
      return ingestionCredentials;
    }
  }
}
