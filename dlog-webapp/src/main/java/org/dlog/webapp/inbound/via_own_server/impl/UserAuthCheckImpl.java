package org.dlog.webapp.inbound.via_own_server.impl;

import com.google.common.base.Preconditions;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.webapp.db.dao.IngestionCredentialRowService;
import org.dlog.webapp.db.rows.IngestionCredentialRow;
import org.dlog.webapp.inbound.via_own_server.UserAuthCheck;
import org.dlog.webapp.security.PasswordHasher;

/**
 * Default {@link UserAuthCheck}: looks the username up among the stored {@linkplain
 * org.dlog.webapp.inbound.via_own_server.IngestionCredentials ingestion credentials} and verifies
 * the password against the hash stored with it.
 */
public class UserAuthCheckImpl implements UserAuthCheck {

  private final IngestionCredentialRowService credentialRowService;
  private final PasswordHasher passwordHasher;

  public UserAuthCheckImpl(
      IngestionCredentialRowService credentialRowService, PasswordHasher passwordHasher) {
    Preconditions.checkNotNull(credentialRowService, "credentialRowService required");
    Preconditions.checkNotNull(passwordHasher, "passwordHasher required");
    this.credentialRowService = credentialRowService;
    this.passwordHasher = passwordHasher;
  }

  @Override
  public boolean isCredentialsOk(DLogCredentials credentials) {
    if (credentials == null || credentials.getUser() == null || credentials.getPassword() == null) {
      return false;
    }

    IngestionCredentialRow credential = credentialRowService.findByUsername(credentials.getUser());
    if (credential == null) {
      return false;
    }

    return passwordHasher.matches(credentials.getPassword(), credential.getPasswordHash());
  }
}
