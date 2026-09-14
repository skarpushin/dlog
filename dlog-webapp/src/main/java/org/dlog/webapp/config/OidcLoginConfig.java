package org.dlog.webapp.config;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.authority.mapping.GrantedAuthoritiesMapper;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;
import org.summerb.security.api.Roles;

@Configuration
@Profile("login-oidc")
public class OidcLoginConfig {

  @Bean
  GrantedAuthoritiesMapper oidcAuthoritiesMapper(
      @Value("${dlog.security.oidc.group-claims:groups,cognito:groups,roles}") String groupClaims) {
    List<String> claims =
        Arrays.stream(groupClaims.split(","))
            .map(String::trim)
            .filter(claim -> !claim.isEmpty())
            .toList();

    return authorities -> {
      Set<GrantedAuthority> mappedAuthorities = new HashSet<>(authorities);
      for (GrantedAuthority authority : authorities) {
        if (authority instanceof OidcUserAuthority oidcAuthority) {
          addAdminAuthorityIfPresent(oidcAuthority.getAttributes(), claims, mappedAuthorities);
        }
      }
      return mappedAuthorities;
    };
  }

  @Bean
  LoginSecurityConfigurer oidcLoginConfigurer(GrantedAuthoritiesMapper authoritiesMapper) {
    return http ->
        http.oauth2Login(
            oauth2 ->
                oauth2.userInfoEndpoint(
                    userInfo -> userInfo.userAuthoritiesMapper(authoritiesMapper)));
  }

  private static void addAdminAuthorityIfPresent(
      Map<String, Object> attributes,
      List<String> groupClaims,
      Set<GrantedAuthority> mappedAuthorities) {
    boolean isAdmin =
        groupClaims.stream()
            .map(attributes::get)
            .flatMap(value -> asValues(value).stream())
            .anyMatch(OidcLoginConfig::isAdminRole);
    if (isAdmin) {
      mappedAuthorities.add(new SimpleGrantedAuthority(Roles.ROLE_ADMIN));
    }
  }

  private static Collection<?> asValues(Object value) {
    if (value instanceof Collection<?> collection) {
      return collection;
    }
    if (value instanceof String string) {
      return Arrays.stream(string.split(",")).map(String::trim).toList();
    }
    return value == null ? List.of() : List.of(value);
  }

  private static boolean isAdminRole(Object role) {
    String normalizedRole = String.valueOf(role).trim();
    return normalizedRole.equalsIgnoreCase(Roles.ROLE_ADMIN)
        || normalizedRole.equalsIgnoreCase("ADMIN")
        || normalizedRole.equalsIgnoreCase("ROLE_ADMIN");
  }
}
