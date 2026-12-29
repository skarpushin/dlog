package org.dlog.webapp.login.impl;

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.UserDetailsManager;
import org.summerb.security.api.Roles;

/**
 * Creates the account of local development when the application is ready. By then the database
 * migration has created the tables which hold the users, so that the account exists from the first
 * start of the application on an empty database on. The account is granted {@link Roles#ROLE_ADMIN}
 * and its password is stored encoded; an account which exists already keeps its password and its
 * roles.
 */
public class LocalDevAdminAccountCreatorImpl implements ApplicationListener<ApplicationReadyEvent> {
  private static final Logger log = LoggerFactory.getLogger(LocalDevAdminAccountCreatorImpl.class);

  private final UserDetailsManager userDetailsManager;
  private final PasswordEncoder passwordEncoder;
  private final String adminUsername;
  private final String adminPassword;

  public LocalDevAdminAccountCreatorImpl(
      UserDetailsManager userDetailsManager,
      PasswordEncoder passwordEncoder,
      String adminUsername,
      String adminPassword) {
    Preconditions.checkNotNull(userDetailsManager, "userDetailsManager must not be null");
    Preconditions.checkNotNull(passwordEncoder, "passwordEncoder must not be null");
    Preconditions.checkArgument(
        !Strings.isNullOrEmpty(adminUsername),
        "adminUsername must not be blank: '%s'",
        adminUsername);
    Preconditions.checkArgument(
        !Strings.isNullOrEmpty(adminPassword), "adminPassword must not be blank");
    this.userDetailsManager = userDetailsManager;
    this.passwordEncoder = passwordEncoder;
    this.adminUsername = adminUsername;
    this.adminPassword = adminPassword;
  }

  /**
   * Creates the account unless it exists already.
   *
   * @param event reports that the application is ready
   */
  @Override
  public void onApplicationEvent(ApplicationReadyEvent event) {
    if (userDetailsManager.userExists(adminUsername)) {
      return;
    }
    userDetailsManager.createUser(
        User.withUsername(adminUsername)
            .passwordEncoder(passwordEncoder::encode)
            .password(adminPassword)
            .authorities(new SimpleGrantedAuthority(Roles.ROLE_ADMIN))
            .build());
    log.info("Created the Web UI account '{}' with the role {}", adminUsername, Roles.ROLE_ADMIN);
  }
}
