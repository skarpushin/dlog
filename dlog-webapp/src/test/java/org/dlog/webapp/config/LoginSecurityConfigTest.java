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
  void oidcAdminGroupIsMappedToApplicationRole() {
    OidcUserAuthority oidcAuthority = mock(OidcUserAuthority.class);
    when(oidcAuthority.getAuthority()).thenReturn("OIDC_USER");
    when(oidcAuthority.getAttributes()).thenReturn(Map.of("groups", List.of("ADMIN")));

    Collection<? extends GrantedAuthority> authorities =
        new OidcLoginConfig()
            .oidcAuthoritiesMapper("groups")
            .mapAuthorities(List.of(oidcAuthority));

    assertTrue(
        authorities.stream()
            .anyMatch(authority -> authority.getAuthority().equals(Roles.ROLE_ADMIN)));
  }

  @Test
  void oidcNonAdminGroupIsNotMappedToApplicationAdminRole() {
    OidcUserAuthority oidcAuthority = mock(OidcUserAuthority.class);
    when(oidcAuthority.getAuthority()).thenReturn("OIDC_USER");
    when(oidcAuthority.getAttributes()).thenReturn(Map.of("groups", List.of("VIEWER")));

    Collection<? extends GrantedAuthority> authorities =
        new OidcLoginConfig()
            .oidcAuthoritiesMapper("groups")
            .mapAuthorities(List.of(oidcAuthority));

    assertTrue(
        authorities.stream()
            .noneMatch(authority -> authority.getAuthority().equals(Roles.ROLE_ADMIN)));
  }

  @Test
  void oidcDlogGroupIsMappedToApplicationDlogRoleButNotAdminRole() {
    OidcUserAuthority oidcAuthority = mock(OidcUserAuthority.class);
    when(oidcAuthority.getAuthority()).thenReturn("OIDC_USER");
    when(oidcAuthority.getAttributes()).thenReturn(Map.of("groups", List.of("DLOG")));

    Collection<? extends GrantedAuthority> authorities =
        new OidcLoginConfig()
            .oidcAuthoritiesMapper("groups")
            .mapAuthorities(List.of(oidcAuthority));

    assertTrue(
        authorities.stream()
            .anyMatch(authority -> authority.getAuthority().equals(DLogRoles.ROLE_DLOG)));
    assertTrue(
        authorities.stream()
            .noneMatch(authority -> authority.getAuthority().equals(Roles.ROLE_ADMIN)));
  }

  @Test
  void oidcRoleDlogGroupIsMappedToApplicationDlogRoleCaseInsensitively() {
    OidcUserAuthority oidcAuthority = mock(OidcUserAuthority.class);
    when(oidcAuthority.getAuthority()).thenReturn("OIDC_USER");
    when(oidcAuthority.getAttributes()).thenReturn(Map.of("groups", List.of("role_dlog")));

    Collection<? extends GrantedAuthority> authorities =
        new OidcLoginConfig()
            .oidcAuthoritiesMapper("groups")
            .mapAuthorities(List.of(oidcAuthority));

    assertTrue(
        authorities.stream()
            .anyMatch(authority -> authority.getAuthority().equals(DLogRoles.ROLE_DLOG)));
  }

  @Test
  void oidcGroupHoldingBothRolesYieldsBothApplicationRoles() {
    OidcUserAuthority oidcAuthority = mock(OidcUserAuthority.class);
    when(oidcAuthority.getAuthority()).thenReturn("OIDC_USER");
    when(oidcAuthority.getAttributes()).thenReturn(Map.of("groups", List.of("ADMIN", "ROLE_DLOG")));

    Collection<? extends GrantedAuthority> authorities =
        new OidcLoginConfig()
            .oidcAuthoritiesMapper("groups")
            .mapAuthorities(List.of(oidcAuthority));

    assertTrue(
        authorities.stream()
            .anyMatch(authority -> authority.getAuthority().equals(Roles.ROLE_ADMIN)));
    assertTrue(
        authorities.stream()
            .anyMatch(authority -> authority.getAuthority().equals(DLogRoles.ROLE_DLOG)));
  }

  @Test
  void oidcViewerGroupIsMappedToNeitherApplicationRole() {
    OidcUserAuthority oidcAuthority = mock(OidcUserAuthority.class);
    when(oidcAuthority.getAuthority()).thenReturn("OIDC_USER");
    when(oidcAuthority.getAttributes()).thenReturn(Map.of("groups", List.of("VIEWER")));

    Collection<? extends GrantedAuthority> authorities =
        new OidcLoginConfig()
            .oidcAuthoritiesMapper("groups")
            .mapAuthorities(List.of(oidcAuthority));

    assertTrue(
        authorities.stream()
            .noneMatch(authority -> authority.getAuthority().equals(Roles.ROLE_ADMIN)));
    assertTrue(
        authorities.stream()
            .noneMatch(authority -> authority.getAuthority().equals(DLogRoles.ROLE_DLOG)));
  }
}
