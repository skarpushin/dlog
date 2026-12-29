package org.dlog.webapp.config;

import javax.sql.DataSource;
import org.dlog.webapp.login.impl.LocalDevAdminAccountCreatorImpl;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.config.Customizer;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.JdbcUserDetailsManager;
import org.springframework.security.provisioning.UserDetailsManager;

@Configuration
@Profile("login-database")
public class DatabaseLoginConfig {

  @Bean
  PasswordEncoder passwordEncoder() {
    return PasswordEncoderFactories.createDelegatingPasswordEncoder();
  }

  @Bean
  UserDetailsManager userDetailsService(DataSource dataSource) {
    return new JdbcUserDetailsManager(dataSource);
  }

  @Bean
  LoginSecurityConfigurer databaseLoginConfigurer() {
    return http -> http.formLogin(Customizer.withDefaults());
  }

  /**
   * Creates the account of local development when the application is ready, see {@link
   * LocalDevAdminAccountCreatorImpl}.
   */
  @Bean
  @Profile("localdev")
  ApplicationListener<ApplicationReadyEvent> localDevAdminAccountCreator(
      UserDetailsManager userDetailsService,
      PasswordEncoder passwordEncoder,
      @Value("${dlog.localdev.admin.username}") String adminUsername,
      @Value("${dlog.localdev.admin.password}") String adminPassword) {
    return new LocalDevAdminAccountCreatorImpl(
        userDetailsService, passwordEncoder, adminUsername, adminPassword);
  }
}
