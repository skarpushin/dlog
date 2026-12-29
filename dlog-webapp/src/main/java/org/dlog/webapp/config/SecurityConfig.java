package org.dlog.webapp.config;

import java.util.Collections;
import java.util.List;
import org.dlog.client.code.web.DLogUserToLogContextFilter;
import org.dlog.webapp.security.DLogRoles;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.RequestHeaderRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.accept.HeaderContentNegotiationStrategy;
import org.summerb.security.api.Roles;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity(securedEnabled = true, prePostEnabled = true)
public class SecurityConfig {

  @Bean
  SecurityFilterChain filterChain(
      HttpSecurity http,
      ObjectProvider<LoginSecurityConfigurer> loginSecurityConfigurers,
      ObjectProvider<DLogUserToLogContextFilter> dLogUserToLogContextFilters)
      throws Exception {

    http.authorizeHttpRequests(
            (matcher) ->
                matcher
                    .requestMatchers("/actuator/health", "/favicon.ico", "/error")
                    .permitAll()
                    .requestMatchers("/actuator/env", "/actuator/scheduledtasks")
                    .hasAnyAuthority(Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG_READ)
                    .anyRequest()
                    .authenticated())
        .httpBasic(AbstractHttpConfigurer::disable)
        .cors(AbstractHttpConfigurer::disable)
        .csrf(Customizer.withDefaults());

    List<LoginSecurityConfigurer> configurers = loginSecurityConfigurers.orderedStream().toList();
    if (configurers.size() > 1) {
      throw new IllegalStateException(
          "Only one login profile may be active at a time: " + configurers.size() + " configured");
    }
    if (!configurers.isEmpty()) {
      configurers.get(0).configure(http);
    }

    // The user of a request is known only after the authentication filters have run
    DLogUserToLogContextFilter dLogUserToLogContextFilter =
        dLogUserToLogContextFilters.getIfAvailable();
    if (dLogUserToLogContextFilter != null) {
      http.addFilterAfter(dLogUserToLogContextFilter, AnonymousAuthenticationFilter.class);
    }

    return http.build();
  }

  /**
   * Overrides Spring Security's default request cache so that tool probe requests (most notably
   * Chrome DevTools' {@code /.well-known/appspecific/com.chrome.devtools.json}) are never
   * remembered as "initially requested page". Otherwise such a probe arriving with an expired
   * session replaces the actually requested page, and after a successful login the user is
   * redirected to the probe URL (404) instead of the page they asked for.
   */
  @Bean
  RequestCache requestCache() {
    HttpSessionRequestCache requestCache = new HttpSessionRequestCache();
    requestCache.setRequestMatcher(savedRequestMatcher());
    return requestCache;
  }

  /** Replicates Spring Security's default saved-request matcher, plus a probe-path exclusion. */
  private RequestMatcher savedRequestMatcher() {
    RequestMatcher get =
        new AntPathRequestMatcher("/**", "GET"); // CSRF is enabled in filterChain()
    RequestMatcher notWellKnown =
        new NegatedRequestMatcher(new AntPathRequestMatcher("/.well-known/**"));
    RequestMatcher notFavicon =
        new NegatedRequestMatcher(new AntPathRequestMatcher("/**/favicon.*"));
    RequestMatcher notXhr =
        new NegatedRequestMatcher(
            new RequestHeaderRequestMatcher("X-Requested-With", "XMLHttpRequest"));
    RequestMatcher notJson = notMatchingMediaType(MediaType.APPLICATION_JSON);
    RequestMatcher notMultipart = notMatchingMediaType(MediaType.MULTIPART_FORM_DATA);
    RequestMatcher notTextEventStream = notMatchingMediaType(MediaType.TEXT_EVENT_STREAM);
    return new AndRequestMatcher(
        get, notWellKnown, notFavicon, notJson, notXhr, notMultipart, notTextEventStream);
  }

  private RequestMatcher notMatchingMediaType(MediaType mediaType) {
    MediaTypeRequestMatcher mediaRequest =
        new MediaTypeRequestMatcher(new HeaderContentNegotiationStrategy(), mediaType);
    mediaRequest.setIgnoredMediaTypes(Collections.singleton(MediaType.ALL));
    return new NegatedRequestMatcher(mediaRequest);
  }
}
