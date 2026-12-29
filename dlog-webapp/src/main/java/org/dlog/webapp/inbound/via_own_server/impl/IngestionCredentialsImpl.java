package org.dlog.webapp.inbound.via_own_server.impl;

import com.google.common.base.Preconditions;
import java.util.List;
import org.dlog.webapp.db.dao.IngestionCredentialRowService;
import org.dlog.webapp.db.rows.IngestionCredentialRow;
import org.dlog.webapp.db.validation.IngestionCredentialRowValidation;
import org.dlog.webapp.inbound.via_own_server.IngestionCredentials;
import org.dlog.webapp.security.PasswordHasher;
import org.springframework.transaction.annotation.Transactional;

/**
 * Default {@link IngestionCredentials}: keeps the credentials in the {@code ingestion_credentials}
 * table and stores each password as its hash.
 */
public class IngestionCredentialsImpl implements IngestionCredentials {

  private final IngestionCredentialRowService credentialRowService;
  private final PasswordHasher passwordHasher;
  private final IngestionCredentialRowValidation credentialValidation;

  public IngestionCredentialsImpl(
      IngestionCredentialRowService credentialRowService,
      PasswordHasher passwordHasher,
      IngestionCredentialRowValidation credentialValidation) {
    Preconditions.checkNotNull(credentialRowService, "credentialRowService required");
    Preconditions.checkNotNull(passwordHasher, "passwordHasher required");
    Preconditions.checkNotNull(credentialValidation, "credentialValidation required");
    this.credentialRowService = credentialRowService;
    this.passwordHasher = passwordHasher;
    this.credentialValidation = credentialValidation;
  }

  @Override
  public List<IngestionCredentialRow> findAll() {
    return credentialRowService.findAll(
        credentialRowService.orderBy(IngestionCredentialRow::getUsername).asc());
  }

  @Override
  @Transactional
  public IngestionCredentialRow add(String username, String password) {
    credentialValidation.validatePlainPassword(password);
    IngestionCredentialRow credential = new IngestionCredentialRow();
    credential.setUsername(username);
    credential.setPasswordHash(passwordHasher.hash(password));
    return credentialRowService.create(credential);
  }

  @Override
  @Transactional
  public void changePassword(long id, String password) {
    credentialValidation.validatePlainPassword(password);
    IngestionCredentialRow credential = credentialRowService.getById(id);
    credential.setPasswordHash(passwordHasher.hash(password));
    credentialRowService.update(credential);
  }

  @Override
  @Transactional
  public void delete(long id) {
    credentialRowService.deleteById(id);
  }
}
