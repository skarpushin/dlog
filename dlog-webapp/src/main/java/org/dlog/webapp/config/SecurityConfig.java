package org.dlog.webapp.config;

import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.summerb.security.api.Roles;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity(securedEnabled = true, prePostEnabled = true)
public class SecurityConfig {

  @Bean
  SecurityFilterChain filterChain(
      HttpSecurity http, ObjectProvider<LoginSecurityConfigurer> loginSecurityConfigurers)
      throws Exception {

    http.authorizeHttpRequests(
            (matcher) ->
                matcher
                    .requestMatchers("/actuator/health", "/favicon.ico", "/error")
                    .permitAll()
                    .requestMatchers("/actuator/env", "/actuator/scheduledtasks")
                    .hasAnyAuthority(Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG)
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

    return http.build();
  }
}
