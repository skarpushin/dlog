package org.dlog.webapp.db.validation;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.stream.Stream;
import org.dlog.webapp.db.dao.IngestionCredentialRowService;
import org.dlog.webapp.db.rows.IngestionCredentialRow;
import org.dlog.webapp.security.PasswordHasher;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.summerb.validation.ValidationContextConfig;
import org.summerb.validation.ValidationContextFactory;
import org.summerb.validation.ValidationError;
import org.summerb.validation.ValidationException;
import org.summerb.validation.errors.DuplicateRecord;
import org.summerb.validation.errors.LengthMustBeLessOrEqual;
import org.summerb.validation.errors.MustBeLessOrEqual;
import org.summerb.validation.errors.MustHaveText;

/**
 * Runs the validation through the same context factory the application uses, so the property names
 * in the errors are the real ones, against a row service which holds the credentials of the test
 * only. How a rejected credential leaves the stored ones unchanged is covered by {@code
 * IngestionCredentialsIntegrationTest}.
 */
class IngestionCredentialRowValidationTest {

  private static final AnnotationConfigApplicationContext context =
      new AnnotationConfigApplicationContext(ValidationContextConfig.class);

  /** Holds a stored password which fills the database column. */
  private static final String PASSWORD_HASH =
      "h".repeat(IngestionCredentialRowValidation.MAX_PASSWORD_HASH_LENGTH);

  private final IngestionCredentialRowService credentialRowService =
      mock(IngestionCredentialRowService.class);

  private final IngestionCredentialRowValidation validation =
      new IngestionCredentialRowValidation(
          context.getBean(ValidationContextFactory.class), credentialRowService);

  @AfterAll
  static void closeContext() {
    context.close();
  }

  @Test
  void newCredentialWithFreeUsernameIsAccepted() {
    // GIVEN: no credential uses the username
    when(credentialRowService.findByUsername("client")).thenReturn(null);

    // WHEN: a new credential with the username is validated
    // THEN: it passes
    assertDoesNotThrow(
        () -> validation.validateForCreate(credential(null, "client", PASSWORD_HASH)));
  }

  @Test
  void usernameOfAnotherCredentialIsRejectedAsDuplicateRecord() {
    // GIVEN: the username belongs to the credential with the id 7
    when(credentialRowService.findByUsername("client"))
        .thenReturn(credential(7L, "client", PASSWORD_HASH));

    // WHEN: a new credential with the same username is validated
    ValidationError error =
        onlyErrorOf(() -> validation.validateForCreate(credential(null, "client", PASSWORD_HASH)));

    // THEN: the error is a DuplicateRecord on the username
    DuplicateRecord duplicate = assertInstanceOf(DuplicateRecord.class, error);
    assertEquals("username", duplicate.getPropertyName());
  }

  @Test
  void usernameOfTheValidatedCredentialItselfIsNotTaken() {
    // GIVEN: the credential with the id 7 is stored with the username
    when(credentialRowService.findByUsername("client"))
        .thenReturn(credential(7L, "client", PASSWORD_HASH));
    IngestionCredentialRow stored = credential(7L, "client", PASSWORD_HASH);
    IngestionCredentialRow changed = credential(7L, "client", "another-hash");

    // WHEN: the stored credential is validated again, as an update of it does
    // THEN: it passes, because its username conflicts with no other credential
    assertDoesNotThrow(() -> validation.validateForUpdate(stored, changed));
  }

  @Test
  void tooLongUsernameIsRejectedWithTheLengthLimit() {
    // GIVEN: a username which is one character longer than its column
    String tooLong = "a".repeat(IngestionCredentialRowValidation.MAX_USERNAME_LENGTH + 1);

    // WHEN: a credential with it is validated
    ValidationError error =
        onlyErrorOf(() -> validation.validateForCreate(credential(null, tooLong, PASSWORD_HASH)));

    // THEN: the error names the username and the limit of the column
    LengthMustBeLessOrEqual tooLongError = assertInstanceOf(LengthMustBeLessOrEqual.class, error);
    assertEquals("username", tooLongError.getPropertyName());
    assertEquals(
        IngestionCredentialRowValidation.MAX_USERNAME_LENGTH,
        (int) tooLongError.getMessageArgs()[0]);
  }

  @Test
  void tooLongPasswordHashIsRejectedWithTheLengthLimit() {
    // GIVEN: a password hash which is one character longer than its column
    String tooLong = PASSWORD_HASH + "h";

    // WHEN: a credential with it is validated
    ValidationError error =
        onlyErrorOf(() -> validation.validateForCreate(credential(null, "client", tooLong)));

    // THEN: the error names the password hash
    LengthMustBeLessOrEqual tooLongError = assertInstanceOf(LengthMustBeLessOrEqual.class, error);
    assertEquals("passwordHash", tooLongError.getPropertyName());
  }

  @Test
  void blankFieldsAreEachRejectedOnce() {
    // GIVEN: a credential with a blank username and without a password hash
    // WHEN: it is validated
    ValidationException rejected =
        assertThrows(
            ValidationException.class,
            () -> validation.validateForCreate(credential(null, " ", null)));

    // THEN: each field is reported once as text which is missing
    assertEquals(
        List.of("username", "passwordHash"),
        rejected.getErrors().stream().map(ValidationError::getPropertyName).toList());
    assertTrue(
        rejected.getErrors().stream().allMatch(MustHaveText.class::isInstance),
        rejected.getErrors().toString());
  }

  @ParameterizedTest
  @MethodSource("passwordsAtMostTheHashLimit")
  void plainPasswordAtMostTheHashLimitIsAccepted(String password) {
    // GIVEN: a password of which bcrypt hashes every byte
    // WHEN: it is validated
    // THEN: it passes
    assertDoesNotThrow(() -> validation.validatePlainPassword(password));
  }

  static Stream<String> passwordsAtMostTheHashLimit() {
    return Stream.of(
        "123",
        "p".repeat(PasswordHasher.MAX_PASSWORD_BYTES),
        // 36 two-byte characters are 72 bytes
        "é".repeat(36));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " "})
  void blankPlainPasswordIsRejected(String password) {
    // GIVEN: no password or a blank one
    // WHEN: it is validated
    ValidationError error = onlyErrorOf(() -> validation.validatePlainPassword(password));

    // THEN: the error is a MustHaveText on the password
    assertEquals(MustHaveText.class, error.getClass());
    assertEquals("password", error.getPropertyName());
  }

  @ParameterizedTest
  @MethodSource("passwordsLongerThanTheHashLimit")
  void plainPasswordLongerThanTheHashLimitIsRejectedWithTheLimitInBytes(String password) {
    // GIVEN: a password with more bytes than bcrypt hashes
    // WHEN: it is validated
    ValidationError error = onlyErrorOf(() -> validation.validatePlainPassword(password));

    // THEN: the error names the password and the limit in bytes
    MustBeLessOrEqual tooLongError = assertInstanceOf(MustBeLessOrEqual.class, error);
    assertEquals("password", tooLongError.getPropertyName());
    assertEquals(PasswordHasher.MAX_PASSWORD_BYTES, (int) tooLongError.getMessageArgs()[0]);
  }

  static Stream<String> passwordsLongerThanTheHashLimit() {
    return Stream.of(
        "p".repeat(PasswordHasher.MAX_PASSWORD_BYTES + 1),
        // 37 two-byte characters are 74 bytes
        "é".repeat(37));
  }

  /** Runs the validation and returns the only error which rejects it. */
  private static ValidationError onlyErrorOf(Runnable validationCall) {
    ValidationException rejected = assertThrows(ValidationException.class, validationCall::run);
    assertEquals(1, rejected.getErrors().size(), rejected.getErrors().toString());
    return rejected.getErrors().get(0);
  }

  private static IngestionCredentialRow credential(Long id, String username, String passwordHash) {
    IngestionCredentialRow ret = new IngestionCredentialRow();
    ret.setId(id);
    ret.setUsername(username);
    ret.setPasswordHash(passwordHash);
    return ret;
  }
}
