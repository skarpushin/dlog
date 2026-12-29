package org.dlog.webapp.inbound.via_own_server.impl;

import com.google.common.base.Preconditions;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.dlog.webapp.db.dao.IngestionCredentialRowService;
import org.dlog.webapp.db.rows.IngestionCredentialRow;
import org.dlog.webapp.inbound.via_own_server.IngestionCredentials;
import org.dlog.webapp.security.PasswordHasher;
import org.springframework.transaction.annotation.Transactional;
import org.summerb.validation.ValidationContext;
import org.summerb.validation.ValidationContextFactory;

/**
 * Default {@link IngestionCredentials}: keeps the credentials in the {@code ingestion_credentials}
 * table and stores each password as its hash.
 */
public class IngestionCredentialsImpl implements IngestionCredentials {

  private final IngestionCredentialRowService credentialRowService;
  private final PasswordHasher passwordHasher;
  private final ValidationContextFactory validationContextFactory;

  public IngestionCredentialsImpl(
      IngestionCredentialRowService credentialRowService,
      PasswordHasher passwordHasher,
      ValidationContextFactory validationContextFactory) {
    Preconditions.checkNotNull(credentialRowService, "credentialRowService required");
    Preconditions.checkNotNull(passwordHasher, "passwordHasher required");
    Preconditions.checkNotNull(validationContextFactory, "validationContextFactory required");
    this.credentialRowService = credentialRowService;
    this.passwordHasher = passwordHasher;
    this.validationContextFactory = validationContextFactory;
  }

  @Override
  public List<IngestionCredentialRow> findAll() {
    return credentialRowService.findAll(
        credentialRowService.orderBy(IngestionCredentialRow::getUsername).asc());
  }

  @Override
  @Transactional
  public IngestionCredentialRow add(String username, String password) {
    validatePassword(password);
    IngestionCredentialRow credential = new IngestionCredentialRow();
    credential.setUsername(username);
    credential.setPasswordHash(passwordHasher.hash(password));
    return credentialRowService.create(credential);
  }

  @Override
  @Transactional
  public void changePassword(long id, String password) {
    validatePassword(password);
    IngestionCredentialRow credential = credentialRowService.getById(id);
    credential.setPasswordHash(passwordHasher.hash(password));
    credentialRowService.update(credential);
  }

  @Override
  @Transactional
  public void delete(long id) {
    credentialRowService.deleteById(id);
  }

  /**
   * Validates the plain password before it is hashed. The hash cannot be validated instead: it has
   * the same length whatever the password is, so only the plain password tells how long it is.
   */
  private void validatePassword(String password) {
    // TODO: Put this check into the IngestionCredentialRowValidation
    ValidationContext<IngestionCredentialsImpl> ctx = validationContextFactory.buildFor(this);
    if (ctx.hasText(password, "password")) {
      ctx.le(
          password.getBytes(StandardCharsets.UTF_8).length,
          PasswordHasher.MAX_PASSWORD_BYTES,
          "password");
    }
    ctx.throwIfHasErrors();
  }
}
