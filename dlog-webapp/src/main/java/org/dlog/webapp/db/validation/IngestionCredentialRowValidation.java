package org.dlog.webapp.db.validation;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Pattern;
import org.dlog.webapp.db.dao.IngestionCredentialRowService;
import org.dlog.webapp.db.rows.IngestionCredentialRow;
import org.dlog.webapp.security.PasswordHasher;
import org.summerb.easycrud.validation.EasyCrudValidationStrategyAbstract;
import org.summerb.validation.ValidationContext;
import org.summerb.validation.ValidationContextFactory;
import org.summerb.validation.ValidationException;
import org.summerb.validation.errors.DuplicateRecord;
import org.summerb.validation.errors.MustMatchPattern;

/**
 * Validates an ingestion credential before it is stored. Its username must be one word without
 * whitespace, which no other credential uses, and its password hash must be set. Both must fit
 * their database columns. The plain password is validated by {@link #validatePlainPassword} before
 * it is hashed.
 */
public class IngestionCredentialRowValidation
    extends EasyCrudValidationStrategyAbstract<IngestionCredentialRow> {

  /** Holds the length limit of the database column. */
  public static final int MAX_USERNAME_LENGTH = 50;

  /**
   * Holds the length limit of the database column, which is as wide as the <code>password</code>
   * column of the <code>users</code> table.
   */
  static final int MAX_PASSWORD_HASH_LENGTH = 500;

  private static final Pattern SINGLE_WORD = Pattern.compile("\\S+");

  /** Holds the name of the field which the errors of {@link #validatePlainPassword} refer to. */
  private static final String PASSWORD_FIELD = "password";

  private final IngestionCredentialRowService credentialRowService;

  public IngestionCredentialRowValidation(
      ValidationContextFactory validationContextFactory,
      IngestionCredentialRowService credentialRowService) {
    this.validationContextFactory = validationContextFactory;
    this.credentialRowService = credentialRowService;
  }

  /**
   * Validates the plain password of a credential before it is hashed. Its length cannot be
   * validated through the hash, which has the same length whatever the password is.
   *
   * @param password the password as it was entered; {@code null} is rejected like a blank password
   * @throws ValidationException when the password is blank or longer than {@link
   *     PasswordHasher#MAX_PASSWORD_BYTES} UTF-8 bytes
   */
  public void validatePlainPassword(String password) {
    ValidationContext<IngestionCredentialRowValidation> ctx =
        validationContextFactory.buildFor(this);
    if (ctx.hasText(password, PASSWORD_FIELD)) {
      ctx.le(
          password.getBytes(StandardCharsets.UTF_8).length,
          PasswordHasher.MAX_PASSWORD_BYTES,
          PASSWORD_FIELD);
    }
    ctx.throwIfHasErrors();
  }

  @Override
  protected void validate(
      IngestionCredentialRow row, ValidationContext<IngestionCredentialRow> ctx) {
    if (ctx.hasText(IngestionCredentialRow::getUsername)) {
      ctx.matches(
          IngestionCredentialRow::getUsername,
          SINGLE_WORD.asMatchPredicate(),
          MustMatchPattern.MESSAGE_CODE);
      ctx.lengthLe(IngestionCredentialRow::getUsername, MAX_USERNAME_LENGTH);
      if (isUsernameInUseByAnotherCredential(row)) {
        ctx.add(new DuplicateRecord(ctx.getPropertyName(IngestionCredentialRow::getUsername)));
      }
    }
    ctx.hasText(IngestionCredentialRow::getPasswordHash);
    ctx.lengthLe(IngestionCredentialRow::getPasswordHash, MAX_PASSWORD_HASH_LENGTH);
  }

  /**
   * Tells whether a credential of the same username exists already. The credential being validated
   * does not count, so that an update of a credential passes.
   */
  private boolean isUsernameInUseByAnotherCredential(IngestionCredentialRow row) {
    IngestionCredentialRow existing = credentialRowService.findByUsername(row.getUsername());
    return existing != null && !Objects.equals(existing.getId(), row.getId());
  }
}
