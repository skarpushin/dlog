package org.dlog.webapp.db.validation;

import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.dlog.webapp.db.rows.IngestionCredentialRow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.summerb.easycrud.validation.EasyCrudValidationStrategyAbstract;
import org.summerb.validation.ValidationContext;
import org.summerb.validation.ValidationContextFactory;
import org.summerb.validation.errors.DuplicateRecord;
import org.summerb.validation.errors.LengthMustBeLessOrEqual;
import org.summerb.validation.errors.MustMatchPattern;

/**
 * Validates an ingestion credential before it is stored. Its username must be one word without
 * whitespace, which no other credential uses, and its password hash must be set. Both must fit
 * their database columns.
 */
public class IngestionCredentialRowValidation
    extends EasyCrudValidationStrategyAbstract<IngestionCredentialRow> {

  /** Holds the length limit of the database column. */
  public static final int MAX_USERNAME_LENGTH = 50;

  /** Holds the length of a bcrypt hash, which is the length limit of the database column. */
  static final int MAX_PASSWORD_HASH_LENGTH = 60;

  private static final Pattern SINGLE_WORD = Pattern.compile("\\S+");

  private static final String USERNAME_IN_USE =
      """
      SELECT COUNT(*)
      FROM ingestion_credentials
      WHERE username = ?
      """;

  private static final String USERNAME_IN_USE_BY_ANOTHER_CREDENTIAL =
      """
      SELECT COUNT(*)
      FROM ingestion_credentials
      WHERE username = ?
        AND id <> ?
      """;

  private final JdbcTemplate jdbcTemplate;

  public IngestionCredentialRowValidation(
      ValidationContextFactory validationContextFactory, DataSource dataSource) {
    this.validationContextFactory = validationContextFactory;
    this.jdbcTemplate = new JdbcTemplate(dataSource);
  }

  @Override
  protected void validate(
      IngestionCredentialRow row, ValidationContext<IngestionCredentialRow> ctx) {
    if (ctx.hasText(IngestionCredentialRow::getUsername)) {
      ctx.matches(
          IngestionCredentialRow::getUsername,
          SINGLE_WORD.asMatchPredicate(),
          MustMatchPattern.MESSAGE_CODE);
      if (row.getUsername().length() > MAX_USERNAME_LENGTH) {
        // TODO: Use ctx.lengthLe() instead
        ctx.add(
            IngestionCredentialRow::getUsername,
            LengthMustBeLessOrEqual.MESSAGE_CODE,
            MAX_USERNAME_LENGTH);
      }
      if (isUsernameInUseByAnotherCredential(row)) {
        // TODO: Add DuplicateRecord validation error itself
        ctx.add(IngestionCredentialRow::getUsername, DuplicateRecord.MESSAGE_CODE);
      }
    }
    if (ctx.hasText(IngestionCredentialRow::getPasswordHash)
        // TODO: Use ctx.lengthLe() instead
        && row.getPasswordHash().length() > MAX_PASSWORD_HASH_LENGTH) {
      ctx.add(
          IngestionCredentialRow::getPasswordHash,
          LengthMustBeLessOrEqual.MESSAGE_CODE,
          MAX_PASSWORD_HASH_LENGTH);
    }
  }

  /**
   * Tells whether a credential of the same username exists already. The credential being validated
   * does not count, so that an update of a credential passes.
   */
  private boolean isUsernameInUseByAnotherCredential(IngestionCredentialRow row) {
    // TODO: Why manual SQL queries? Use @SqlQuery on the IngestionCredentialRowService, register
    //  insecure bean (does not have any other injections) and inject it into this validator
    Long others;
    if (row.getId() == null) {
      others = jdbcTemplate.queryForObject(USERNAME_IN_USE, Long.class, row.getUsername());
    } else {
      others =
          jdbcTemplate.queryForObject(
              USERNAME_IN_USE_BY_ANOTHER_CREDENTIAL, Long.class, row.getUsername(), row.getId());
    }
    return others != null && others > 0;
  }
}
