package org.dlog.webapp.login.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.dlog.webapp.config.DatabaseLoginConfig;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Checks the account of local development on each supported database. Every test starts the
 * application under test the way a developer starts it, with the profile group of the shipped
 * property files, the database migration and the database login, on an empty database of its own in
 * the container of the test instead of the one of Docker Compose.
 *
 * <p>The class is skipped automatically when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class LocalDevAdminAccountCreatorIntegrationTest {

  private static final String DB_PASSWORD = "dlog-it-password";

  /** The account which README-server.md names for a backend started from an IDE. */
  private static final String ADMIN_USERNAME = "admin";

  private static final String ADMIN_PASSWORD = "pwd1";

  private static final AtomicInteger DATABASE_COUNTER = new AtomicInteger();

  /** The user of this container is its superuser, which may create databases for the tests. */
  @Container
  private static final PostgreSQLContainer<?> POSTGRES =
      new PostgreSQLContainer<>(DockerImageName.parse("postgres:17.4-alpine"))
          .withDatabaseName("dlog")
          .withUsername("dlog")
          .withPassword(DB_PASSWORD);

  /** The user of this container is root, which may create databases for the tests. */
  @Container
  private static final MariaDBContainer<?> MARIADB =
      new MariaDBContainer<>(DockerImageName.parse("mariadb:11.4.5"))
          .withDatabaseName("dlog")
          .withUsername("root")
          .withPassword(DB_PASSWORD);

  /** Names the profiles of local development, one per database for a parameterized test. */
  static Stream<String> localDevProfiles() {
    return Stream.of("localdev-postgresql", "localdev-mariadb");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("localDevProfiles")
  void applicationReady_emptyDatabase_createsTheEnabledAdminAccountWithAnEncodedPassword(
      String localDevProfile) {
    // GIVEN the database is empty
    JdbcDatabaseContainer<?> database = database(localDevProfile);
    String jdbcUrl = createEmptyDatabase(database);

    // WHEN the application is ready
    try (ConfigurableApplicationContext context =
        startApplication(jdbcUrl, database, localDevProfile)) {
      // THEN the account of the property file exists, enabled, with the admin role and a password
      // which is stored encoded
      JdbcTemplate jdbc = jdbcTemplate(context.getBean(DataSource.class));
      assertEquals(List.of("ROLE_ADMIN"), storedAuthorities(jdbc, ADMIN_USERNAME));
      assertTrue(storedAccountEnabled(jdbc, ADMIN_USERNAME), "the account must be enabled");
      String storedPassword = storedPassword(jdbc, ADMIN_USERNAME);
      assertTrue(
          storedPassword.startsWith("{bcrypt}"),
          "the password must be stored encoded, but is stored as " + storedPassword);
      assertTrue(
          context.getBean(PasswordEncoder.class).matches(ADMIN_PASSWORD, storedPassword),
          "the stored password must be the one of the property file");
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("localDevProfiles")
  void applicationReady_accountExistsAlready_keepsItsPassword(String localDevProfile) {
    // GIVEN an earlier start created the account, and its password was changed by hand since
    JdbcDatabaseContainer<?> database = database(localDevProfile);
    String jdbcUrl = createEmptyDatabase(database);
    try (ConfigurableApplicationContext earlierStart =
        startApplication(jdbcUrl, database, localDevProfile)) {
      jdbcTemplate(earlierStart.getBean(DataSource.class))
          .update(
              """
              UPDATE users
              SET password = ?
              WHERE username = ?
              """,
              "{noop}changed-by-hand",
              ADMIN_USERNAME);
    }

    // WHEN the application is ready again
    try (ConfigurableApplicationContext context =
        startApplication(jdbcUrl, database, localDevProfile)) {
      // THEN the account kept its password
      assertEquals(
          "{noop}changed-by-hand",
          storedPassword(jdbcTemplate(context.getBean(DataSource.class)), ADMIN_USERNAME));
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("localDevProfiles")
  void applicationReady_withoutTheLocalDevProfile_createsNoAccount(String localDevProfile) {
    // GIVEN the database is empty
    JdbcDatabaseContainer<?> database = database(localDevProfile);
    String jdbcUrl = createEmptyDatabase(database);
    String deploymentProfiles =
        "localdev-postgresql".equals(localDevProfile)
            ? "db-postgresql,login-database"
            : "db-mariadb,login-database";

    // WHEN the application is ready with the profiles of a deployment
    try (ConfigurableApplicationContext context =
        startApplication(jdbcUrl, database, deploymentProfiles)) {
      // THEN no account was created
      assertEquals(0, countAccounts(jdbcTemplate(context.getBean(DataSource.class))));
    }
  }

  /**
   * Connects the database, the database migration and the database login as the application does.
   */
  @Configuration
  @Import({
    DataSourceAutoConfiguration.class,
    LiquibaseAutoConfiguration.class,
    DatabaseLoginConfig.class
  })
  static class DatabaseAndLogin {}

  /** Returns the database container which the profile group of the given profile connects to. */
  private static JdbcDatabaseContainer<?> database(String localDevProfile) {
    return "localdev-postgresql".equals(localDevProfile) ? POSTGRES : MARIADB;
  }

  /**
   * Creates an empty database in the given container for one test, and returns the JDBC URL which
   * connects to it.
   */
  private static String createEmptyDatabase(JdbcDatabaseContainer<?> database) {
    String databaseName = "dlog_it_" + DATABASE_COUNTER.incrementAndGet();
    jdbcTemplate(database)
        .execute("""
            CREATE DATABASE %s
            """.formatted(databaseName));
    return database.getJdbcUrl().replace("/" + database.getDatabaseName(), "/" + databaseName);
  }

  /**
   * Starts the application under test on the database of the given JDBC URL, with the given active
   * profiles. It returns when the application is ready.
   */
  private static ConfigurableApplicationContext startApplication(
      String jdbcUrl, JdbcDatabaseContainer<?> database, String activeProfiles) {
    return new SpringApplicationBuilder(DatabaseAndLogin.class)
        .web(WebApplicationType.NONE)
        .bannerMode(Banner.Mode.OFF)
        .run(
            "--spring.profiles.active=" + activeProfiles,
            "--spring.datasource.url=" + jdbcUrl,
            "--spring.datasource.username=" + database.getUsername(),
            "--spring.datasource.password=" + database.getPassword(),
            "--logging.level.root=WARN");
  }

  /** Returns a JDBC template on the database of the given container, outside of any application. */
  private static JdbcTemplate jdbcTemplate(JdbcDatabaseContainer<?> database) {
    return new JdbcTemplate(
        new DriverManagerDataSource(
            database.getJdbcUrl(), database.getUsername(), database.getPassword()));
  }

  private static JdbcTemplate jdbcTemplate(DataSource dataSource) {
    return new JdbcTemplate(dataSource);
  }

  private static String storedPassword(JdbcTemplate jdbc, String username) {
    return jdbc.queryForObject(
        """
        SELECT users.password
        FROM users
        WHERE users.username = ?
        """,
        String.class,
        username);
  }

  private static boolean storedAccountEnabled(JdbcTemplate jdbc, String username) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
            SELECT users.enabled
            FROM users
            WHERE users.username = ?
            """,
            Boolean.class,
            username));
  }

  private static List<String> storedAuthorities(JdbcTemplate jdbc, String username) {
    return jdbc.queryForList(
        """
        SELECT authorities.authority
        FROM authorities
        WHERE authorities.username = ?
        ORDER BY authorities.authority
        """,
        String.class,
        username);
  }

  private static int countAccounts(JdbcTemplate jdbc) {
    return jdbc.queryForObject(
        """
        SELECT COUNT(*)
        FROM users
        """, Integer.class);
  }
}
