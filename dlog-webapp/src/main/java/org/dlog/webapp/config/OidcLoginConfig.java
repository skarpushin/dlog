package org.dlog.webapp.config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.dlog.webapp.security.DLogRoles;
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

  /**
   * Maps a group of the authentication provider, as its name appears in a claim, to the application
   * role it grants. A group is looked up ignoring case and surrounding whitespace.
   */
  private static final Map<String, String> APPLICATION_ROLE_BY_GROUP =
      Map.of(
          "ADMIN", Roles.ROLE_ADMIN,
          "ROLE_ADMIN", Roles.ROLE_ADMIN,
          "DLOG_READ", DLogRoles.ROLE_DLOG_READ,
          "ROLE_DLOG_READ", DLogRoles.ROLE_DLOG_READ,
          "DLOG_CONFIGURE", DLogRoles.ROLE_DLOG_CONFIGURE,
          "ROLE_DLOG_CONFIGURE", DLogRoles.ROLE_DLOG_CONFIGURE);

  @Bean
  GrantedAuthoritiesMapper oidcAuthoritiesMapper(
      @Value("${dlog.security.oidc.group-claims}") String groupClaims) {
    List<String> claims =
        Arrays.stream(groupClaims.split(","))
            .map(String::trim)
            .filter(claim -> !claim.isEmpty())
            .toList();

    return authorities -> {
      Set<GrantedAuthority> mappedAuthorities = new HashSet<>(authorities);
      for (GrantedAuthority authority : authorities) {
        if (authority instanceof OidcUserAuthority oidcAuthority) {
          addRolesIfPresent(oidcAuthority.getAttributes(), claims, mappedAuthorities);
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

  private static void addRolesIfPresent(
      Map<String, Object> attributes,
      List<String> groupClaims,
      Set<GrantedAuthority> mappedAuthorities) {
    for (GrantedAuthority role : rolesToGrantIfPresent(attributes, groupClaims)) {
      mappedAuthorities.add(role);
    }
  }

  private static Collection<GrantedAuthority> rolesToGrantIfPresent(
      Map<String, Object> attributes, List<String> groupClaims) {
    List<GrantedAuthority> ret = new ArrayList<>();
    for (String claim : groupClaims) {
      for (Object value : asValues(attributes.get(claim))) {
        String applicationRole = APPLICATION_ROLE_BY_GROUP.get(groupNameOf(value));
        if (applicationRole != null) {
          ret.add(new SimpleGrantedAuthority(applicationRole));
        }
      }
    }
    return ret;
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

  private static String groupNameOf(Object value) {
    return String.valueOf(value).trim().toUpperCase(Locale.ROOT);
  }
}
