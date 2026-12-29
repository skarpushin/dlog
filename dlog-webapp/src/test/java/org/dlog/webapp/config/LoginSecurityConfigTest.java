package org.dlog.webapp.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.dlog.webapp.security.DLogRoles;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;
import org.springframework.security.provisioning.JdbcUserDetailsManager;
import org.summerb.security.api.Roles;

class LoginSecurityConfigTest {

  @Test
  void databaseLoginConfigIsEnabledOnlyForDatabaseProfile() {
    Profile profile = DatabaseLoginConfig.class.getAnnotation(Profile.class);

    assertNotNull(profile);
    assertEquals("login-database", profile.value()[0]);
  }

  @Test
  void oidcLoginConfigIsEnabledOnlyForOidcProfile() {
    Profile profile = OidcLoginConfig.class.getAnnotation(Profile.class);

    assertNotNull(profile);
    assertEquals("login-oidc", profile.value()[0]);
  }

  @Test
  void databaseLoginProvidesJdbcUserStoreAndDelegatingPasswordEncoder() {
    DatabaseLoginConfig config = new DatabaseLoginConfig();
    DataSource dataSource = mock(DataSource.class);

    UserDetailsService userDetailsService = config.userDetailsService(dataSource);
    PasswordEncoder passwordEncoder = config.passwordEncoder();
    String encodedPassword = passwordEncoder.encode("password");

    assertInstanceOf(JdbcUserDetailsManager.class, userDetailsService);
    assertTrue(passwordEncoder.matches("password", encodedPassword));
    assertTrue(encodedPassword.startsWith("{"));
  }

  @Test
  void eachLoginProfileProvidesOneLoginConfigurer() {
    assertNotNull(new DatabaseLoginConfig().databaseLoginConfigurer());
    assertNotNull(new OidcLoginConfig().oidcLoginConfigurer(authorities -> authorities));
    assertEquals(
        1,
        Arrays.stream(DatabaseLoginConfig.class.getDeclaredMethods())
            .filter(method -> method.getName().endsWith("LoginConfigurer"))
            .count());
  }

  @Test
  void oidcAdminGroupIsMappedToAdminRole() {
    assertEquals(Set.of("OIDC_USER", Roles.ROLE_ADMIN), mappedRoles("ADMIN"));
  }

  @Test
  void oidcNonAdminGroupIsMappedToNoApplicationRole() {
    assertEquals(Set.of("OIDC_USER"), mappedRoles("VIEWER"));
  }

  @Test
  void oidcDlogReadGroupIsMappedToTheReadRoleOnly() {
    assertEquals(Set.of("OIDC_USER", DLogRoles.ROLE_DLOG_READ), mappedRoles("DLOG_READ"));
  }

  @Test
  void oidcDlogConfigureGroupIsMappedToTheConfigureRoleOnly() {
    assertEquals(Set.of("OIDC_USER", DLogRoles.ROLE_DLOG_CONFIGURE), mappedRoles("DLOG_CONFIGURE"));
  }

  @Test
  void oidcRoleDlogConfigureGroupIsMappedToTheConfigureRoleCaseInsensitively() {
    assertEquals(
        Set.of("OIDC_USER", DLogRoles.ROLE_DLOG_CONFIGURE), mappedRoles("role_dlog_configure"));
  }

  @Test
  void oidcGroupsHoldingSeveralRolesYieldAllOfThem() {
    assertEquals(
        Set.of(
            "OIDC_USER", Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG_READ, DLogRoles.ROLE_DLOG_CONFIGURE),
        mappedRoles("ROLE_ADMIN", "ROLE_DLOG_READ", "DLOG_CONFIGURE"));
  }

  @Test
  void oidcFormerDlogGroupIsMappedToNoApplicationRole() {
    assertEquals(Set.of("OIDC_USER"), mappedRoles("DLOG"));
  }

  /** Maps a user whose {@code groups} claim holds the given groups and returns its authorities. */
  private static Set<String> mappedRoles(String... groups) {
    OidcUserAuthority oidcAuthority = mock(OidcUserAuthority.class);
    when(oidcAuthority.getAuthority()).thenReturn("OIDC_USER");
    when(oidcAuthority.getAttributes()).thenReturn(Map.of("groups", List.of(groups)));

    Collection<? extends GrantedAuthority> authorities =
        new OidcLoginConfig()
            .oidcAuthoritiesMapper("groups")
            .mapAuthorities(List.of(oidcAuthority));
    return authorities.stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
  }
}
