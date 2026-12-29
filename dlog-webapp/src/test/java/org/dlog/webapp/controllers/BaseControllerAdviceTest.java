package org.dlog.webapp.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.dlog.webapp.security.DLogRoles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class BaseControllerAdviceTest {

  private final BaseControllerAdvice advice = new BaseControllerAdvice();

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @ParameterizedTest(name = "{0} may read: {1}, may configure: {2}")
  @CsvSource({
    "ROLE_ADMIN, true, true",
    "ROLE_DLOG_READ, true, false",
    "ROLE_DLOG_CONFIGURE, false, true",
    "ROLE_USER, false, false"
  })
  void whatTheUserMayDoFollowsTheRoleOfTheUser(String role, boolean canRead, boolean canConfigure) {
    authenticateWithRoles(role);

    assertEquals(canRead, advice.canRead(), "canRead for " + role);
    assertEquals(canConfigure, advice.canConfigure(), "canConfigure for " + role);
  }

  @Test
  void userWhoReadsAndConfiguresMayDoBoth() {
    authenticateWithRoles(DLogRoles.ROLE_DLOG_READ, DLogRoles.ROLE_DLOG_CONFIGURE);

    assertTrue(advice.canRead());
    assertTrue(advice.canConfigure());
  }

  @Test
  void nobodyMayReadOrConfigureWithoutAuthentication() {
    assertFalse(advice.canRead());
    assertFalse(advice.canConfigure());
  }

  private static void authenticateWithRoles(String... roles) {
    SecurityContextHolder.getContext()
        .setAuthentication(new TestingAuthenticationToken("probe-user", "n/a", roles));
  }
}
