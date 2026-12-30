package org.dlog.webapp.config;

import org.dlog.webapp.db.dao.IngestionCredentialRowService;
import org.dlog.webapp.db.validation.IngestionCredentialRowValidation;
import org.dlog.webapp.inbound.via_own_server.IngestionCredentials;
import org.dlog.webapp.inbound.via_own_server.impl.IngestionCredentialsImpl;
import org.dlog.webapp.security.PasswordHasher;
import org.dlog.webapp.security.impl.PasswordHasherImpl;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;

/**
 * Provides the credentials which allow a client to submit logs to the server, together with the
 * hashing of their passwords.
 */
@Configuration
public class IngestionCredentialsConfig {

  @Bean
  PasswordHasher passwordHasher() {
    return new PasswordHasherImpl(PasswordEncoderFactories.createDelegatingPasswordEncoder());
  }

  @Bean
  IngestionCredentials ingestionCredentials(
      IngestionCredentialRowService ingestionCredentialRowService,
      PasswordHasher passwordHasher,
      IngestionCredentialRowValidation credentialValidation) {
    return new IngestionCredentialsImpl(
        ingestionCredentialRowService, passwordHasher, credentialValidation);
  }
}
