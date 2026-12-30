package org.dlog.webapp.inbound.via_own_server.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.webapp.LogsIndexTestContext;
import org.dlog.webapp.config.IngestionCredentialsConfig;
import org.dlog.webapp.db.dao.IngestionCredentialRowService;
import org.dlog.webapp.db.rows.IngestionCredentialRow;
import org.dlog.webapp.db.validation.IngestionCredentialRowValidation;
import org.dlog.webapp.inbound.via_own_server.IngestionCredentials;
import org.dlog.webapp.inbound.via_own_server.UserAuthCheck;
import org.dlog.webapp.security.PasswordHasher;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.summerb.easycrud.exceptions.EntityNotFoundException;
import org.summerb.validation.ValidationError;
import org.summerb.validation.ValidationException;
import org.summerb.validation.errors.DuplicateRecord;
import org.summerb.validation.errors.LengthMustBeLessOrEqual;
import org.summerb.validation.errors.MustBeLessOrEqual;
import org.summerb.validation.errors.MustHaveText;
import org.summerb.validation.errors.MustMatchPattern;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * End-to-end check of the ingestion credentials on the real schema, on both supported databases:
 * the changeset, the scaffolded {@link IngestionCredentialRowService} with its validation, the
 * service which stores the credentials, and the check which verifies the credentials of a client
 * against them.
 *
 * <p>The class is skipped automatically when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class IngestionCredentialsIntegrationTest {

  private static final LogsIndexTestContext logsIndex = new LogsIndexTestContext();

  /** Matches a password which the Web UI stores: {@code {bcrypt}} and a bcrypt hash. */
  private static final String BCRYPT_HASH = "\\{bcrypt\\}\\$2a\\$\\d{2}\\$[./0-9A-Za-z]{53}";

  /** Holds a bcrypt hash which verifies the password {@code 123}. */
  private static final String BCRYPT_HASH_OF_123 =
      "$2a$10$7iCKfULA3Pk5LH//ScwMp.cKpFQczmOjI5.l/Rx8RuBTpdLVcOQF.";

  @BeforeAll
  static void startDatabases() {
    logsIndex.start();
  }

  @AfterAll
  static void stopDatabases() {
    logsIndex.close();
  }

  /** Names the two databases, one argument pair per database for a parameterized test. */
  static Stream<Arguments> databases() {
    return Stream.of(
        Arguments.of("postgres", "db-postgresql"), Arguments.of("mariadb", "db-mariadb"));
  }

  @TempDir Path lineFilesDir;

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void storedCredentialsDecideWhichClientIsAccepted(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyCredentials(profile)) {
      IngestionCredentials credentials = credentials(ctx);
      UserAuthCheck userAuthCheck = userAuthCheck(ctx);

      // GIVEN: no credential is stored, so no client can submit logs
      assertFalse(userAuthCheck.isCredentialsOk(client("client", "123")));

      // WHEN: a credential is added
      IngestionCredentialRow added = credentials.add("client", "123");

      // THEN: only the hash of its password is stored, and it is listed
      String firstHash = passwordHash(ctx, "client");
      assertTrue(firstHash.matches(BCRYPT_HASH), firstHash);
      assertEquals(List.of("client"), usernames(credentials));

      // AND: the client of the credential is accepted, while a wrong password, an unknown
      // username and missing credentials are not
      assertTrue(userAuthCheck.isCredentialsOk(client("client", "123")));
      assertFalse(userAuthCheck.isCredentialsOk(client("client", "124")));
      assertFalse(userAuthCheck.isCredentialsOk(client("other", "123")));
      assertFalse(userAuthCheck.isCredentialsOk(null));

      // WHEN: its password is changed
      credentials.changePassword(added.getId(), "new-secret");

      // THEN: the old password is refused and the new one is accepted
      assertFalse(userAuthCheck.isCredentialsOk(client("client", "123")));
      assertTrue(userAuthCheck.isCredentialsOk(client("client", "new-secret")));
      assertNotEquals(firstHash, passwordHash(ctx, "client"));

      // WHEN: it is deleted
      credentials.delete(added.getId());

      // THEN: no client is accepted, nothing is listed, and the credential cannot be changed
      assertFalse(userAuthCheck.isCredentialsOk(client("client", "new-secret")));
      assertEquals(List.of(), usernames(credentials));
      assertThrows(
          EntityNotFoundException.class, () -> credentials.changePassword(added.getId(), "again"));
      assertThrows(EntityNotFoundException.class, () -> credentials.delete(added.getId()));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void rejectedCredentialLeavesTheStoredOnesUnchanged(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyCredentials(profile)) {
      IngestionCredentials credentials = credentials(ctx);
      credentials.add("client", "123");
      credentials.add("second", "other-secret");
      List<String> stored = List.of("client", "second");

      // GIVEN: stored credentials
      // WHEN: a credential is added which breaks one rule
      // THEN: the error of the rule names the field of the rule and nothing is stored
      assertAddRejected(ctx, "client", "any", DuplicateRecord.class, "username");
      assertAddRejected(ctx, "", "pw", MustHaveText.class, "username");
      assertAddRejected(ctx, "with space", "pw", MustMatchPattern.class, "username");
      assertAddRejected(
          ctx,
          "a".repeat(IngestionCredentialRowValidation.MAX_USERNAME_LENGTH + 1),
          "pw",
          LengthMustBeLessOrEqual.class,
          "username");
      assertAddRejected(ctx, "new-client", "", MustHaveText.class, "password");
      assertAddRejected(ctx, "new-client", " ", MustHaveText.class, "password");
      assertAddRejected(
          ctx,
          "new-client",
          "p".repeat(PasswordHasher.MAX_PASSWORD_BYTES + 1),
          MustBeLessOrEqual.class,
          "password");
      // 37 two-byte characters are 74 bytes
      assertAddRejected(ctx, "new-client", "é".repeat(37), MustBeLessOrEqual.class, "password");
      assertEquals(stored, usernames(credentials));

      // GIVEN: the longest username and the longest password which fit
      // WHEN: they are added
      credentials.add(
          "a".repeat(IngestionCredentialRowValidation.MAX_USERNAME_LENGTH),
          "p".repeat(PasswordHasher.MAX_PASSWORD_BYTES));
      // 36 two-byte characters are 72 bytes
      credentials.add("z-multibyte", "é".repeat(36));

      // THEN: they are stored, ordered by username
      String longestUsername = "a".repeat(IngestionCredentialRowValidation.MAX_USERNAME_LENGTH);
      assertEquals(
          List.of(longestUsername, "client", "second", "z-multibyte"), usernames(credentials));
      assertTrue(userAuthCheck(ctx).isCredentialsOk(client("z-multibyte", "é".repeat(36))));

      // WHEN: the password of a stored credential is changed to a blank one or to a too long one
      IngestionCredentialRow clientCredential = credentialOf(credentials, "client");

      // THEN: every change is rejected on the password field and the old password still works
      assertPasswordChangeRejected(ctx, clientCredential.getId(), "", MustHaveText.class);
      assertPasswordChangeRejected(
          ctx,
          clientCredential.getId(),
          "p".repeat(PasswordHasher.MAX_PASSWORD_BYTES + 1),
          MustBeLessOrEqual.class);
      assertTrue(userAuthCheck(ctx).isCredentialsOk(client("client", "123")));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void storedPasswordIsVerifiedByTheAlgorithmItsPrefixNames(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyCredentials(profile)) {
      JdbcTemplate jdbc = LogsIndexTestContext.jdbcTemplate(ctx);
      UserAuthCheck userAuthCheck = userAuthCheck(ctx);
      // 306 characters together with the prefix: longer than anything the Web UI stores
      String longSecret = "s".repeat(300);

      // GIVEN: credentials which were inserted into the table directly, one per algorithm
      insertCredential(jdbc, "plain", "{noop}" + longSecret);
      insertCredential(jdbc, "hashed", "{bcrypt}" + BCRYPT_HASH_OF_123);
      insertCredential(jdbc, "digested", "{MD5}052d0db5abd11d0f2e59d49e1c2037a1");
      insertCredential(jdbc, "without-prefix", BCRYPT_HASH_OF_123);
      insertCredential(jdbc, "unknown-algorithm", "{xor}secret");

      // WHEN: a client submits the password of each of them
      // THEN: every algorithm which the delegating password encoder knows is verified, and a wrong
      // password is refused
      assertTrue(userAuthCheck.isCredentialsOk(client("plain", longSecret)));
      assertFalse(userAuthCheck.isCredentialsOk(client("plain", "other-secret")));
      assertTrue(userAuthCheck.isCredentialsOk(client("hashed", "123")));
      assertTrue(userAuthCheck.isCredentialsOk(client("digested", "digest-secret")));

      // AND: a stored password which names no known algorithm makes the check throw
      assertThrows(
          IllegalArgumentException.class,
          () -> userAuthCheck.isCredentialsOk(client("without-prefix", "123")));
      assertThrows(
          IllegalArgumentException.class,
          () -> userAuthCheck.isCredentialsOk(client("unknown-algorithm", "secret")));

      // WHEN: the password of the credential which was stored as plain text is changed in the Web
      // UI
      IngestionCredentials credentials = credentials(ctx);
      credentials.changePassword(credentialOf(credentials, "plain").getId(), "new-secret");

      // THEN: the new password is stored with bcrypt, the old one is refused and the new one is
      // accepted
      String changedHash = passwordHash(ctx, "plain");
      assertTrue(changedHash.matches(BCRYPT_HASH), changedHash);
      assertFalse(userAuthCheck.isCredentialsOk(client("plain", longSecret)));
      assertTrue(userAuthCheck.isCredentialsOk(client("plain", "new-secret")));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("databases")
  void changesetCreatesTheTableWithOneCredentialPerUsername(String db, String profile) {
    try (AnnotationConfigApplicationContext ctx = emptyCredentials(profile)) {
      JdbcTemplate jdbc = LogsIndexTestContext.jdbcTemplate(ctx);

      // GIVEN: the schema
      // WHEN: its columns are counted
      // THEN: the table holds the username and the hash of the password
      assertEquals(1, columnCount(jdbc, "ingestion_credentials", "username"));
      assertEquals(1, columnCount(jdbc, "ingestion_credentials", "password_hash"));

      // WHEN: two rows with the same username are inserted directly
      jdbc.update(
          """
          INSERT INTO ingestion_credentials (username, password_hash)
          VALUES ('client', 'hash')
          """);

      // THEN: the database refuses the second one
      assertThrows(
          DuplicateKeyException.class,
          () ->
              jdbc.update(
                  """
                  INSERT INTO ingestion_credentials (username, password_hash)
                  VALUES ('client', 'another-hash')
                  """));
    }
  }

  private static DLogCredentials client(String username, String password) {
    return new DLogCredentials(username, password);
  }

  private void assertAddRejected(
      AnnotationConfigApplicationContext ctx,
      String username,
      String password,
      Class<? extends ValidationError> error,
      String field) {
    ValidationError rejected =
        onlyErrorOfRejection(() -> credentials(ctx).add(username, password), username);
    assertInstanceOf(error, rejected, username);
    assertEquals(field, rejected.getPropertyName(), username);
  }

  private void assertPasswordChangeRejected(
      AnnotationConfigApplicationContext ctx,
      long id,
      String password,
      Class<? extends ValidationError> error) {
    ValidationError rejected =
        onlyErrorOfRejection(() -> credentials(ctx).changePassword(id, password), password);
    assertInstanceOf(error, rejected, password);
    assertEquals("password", rejected.getPropertyName(), password);
  }

  /** Runs the rejected change and returns the only error which rejects it. */
  private static ValidationError onlyErrorOfRejection(Runnable change, String subject) {
    ValidationException rejected = assertThrows(ValidationException.class, change::run, subject);
    assertEquals(1, rejected.getErrors().size(), subject);
    return rejected.getErrors().get(0);
  }

  private static List<String> usernames(IngestionCredentials credentials) {
    return credentials.findAll().stream().map(IngestionCredentialRow::getUsername).toList();
  }

  /** Finds a stored credential by its username. */
  private static IngestionCredentialRow credentialOf(
      IngestionCredentials credentials, String username) {
    return credentials.findAll().stream()
        .filter(credential -> username.equals(credential.getUsername()))
        .findFirst()
        .orElseThrow();
  }

  /** Inserts a credential the way an administrator does who bypasses the Web UI. */
  private static void insertCredential(JdbcTemplate jdbc, String username, String passwordHash) {
    jdbc.update(
        """
        INSERT INTO ingestion_credentials (username, password_hash)
        VALUES (?, ?)
        """,
        username,
        passwordHash);
  }

  private static String passwordHash(ApplicationContext ctx, String username) {
    return LogsIndexTestContext.jdbcTemplate(ctx)
        .queryForObject(
            """
            SELECT password_hash
            FROM ingestion_credentials
            WHERE username = ?
            """,
            String.class,
            username);
  }

  private static int columnCount(JdbcTemplate jdbc, String tableName, String columnName) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM information_schema.columns WHERE table_name = ? AND column_name = ?",
        Integer.class,
        tableName,
        columnName);
  }

  /** Builds the application context of the given database on an empty credentials table. */
  private AnnotationConfigApplicationContext emptyCredentials(String profile) {
    AnnotationConfigApplicationContext ctx =
        logsIndex.buildContext(
            profile, lineFilesDir.toString(), Map.of(), IngestionCredentialsConfig.class);
    LogsIndexTestContext.deleteStoredRows(ctx);
    return ctx;
  }

  private static IngestionCredentials credentials(ApplicationContext ctx) {
    return ctx.getBean(IngestionCredentials.class);
  }

  /** Builds the check the way the application registers it, on the context of the database. */
  private static UserAuthCheck userAuthCheck(ApplicationContext ctx) {
    return new UserAuthCheckImpl(
        ctx.getBean("ingestionCredentialRowService", IngestionCredentialRowService.class),
        ctx.getBean(PasswordHasher.class));
  }
}
