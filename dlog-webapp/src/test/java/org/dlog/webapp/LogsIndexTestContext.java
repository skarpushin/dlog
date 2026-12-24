package org.dlog.webapp;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.dlog.webapp.config.DataAccessConfig;
import org.dlog.webapp.config.EasyCrudConfigMariaDB;
import org.dlog.webapp.config.EasyCrudConfigPostgres;
import org.dlog.webapp.config.LogsPersistConfig;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Provides the logs index of the application for integration tests: each of the two supported
 * databases as a container, and an application context which imports the production configuration
 * of the data layer and of the log storage, so that the tests run against the real row services,
 * the real persister and the real file storage.
 *
 * <p>A test class owns one instance, starts it in {@code @BeforeAll} and closes it in
 * {@code @AfterAll}, so that every class gets empty databases. The test class is annotated with
 * {@code @Testcontainers(disabledWithoutDocker = true)} to be skipped where Docker is not
 * available.
 */
public final class LogsIndexTestContext implements AutoCloseable {
  private static final String DB_PASSWORD = "dlog-it-password";

  private final PostgreSQLContainer<?> postgres =
      new PostgreSQLContainer<>(DockerImageName.parse("postgres:17.4-alpine"))
          .withDatabaseName("dlog")
          .withUsername("dlog")
          .withPassword(DB_PASSWORD);

  private final MariaDBContainer<?> mariadb =
      new MariaDBContainer<>(DockerImageName.parse("mariadb:11.4.5"))
          .withDatabaseName("dlog")
          .withUsername("dlog")
          .withPassword(DB_PASSWORD);

  /** Names the two databases, one argument pair per database for a parameterized test. */
  public static Stream<Arguments> databases() {
    return Stream.of(
        Arguments.of("postgres", "db-postgresql"), Arguments.of("mariadb", "db-mariadb"));
  }

  /** Starts both databases. Starting an already running database changes nothing. */
  public void start() {
    postgres.start();
    mariadb.start();
  }

  @Override
  public void close() {
    postgres.stop();
    mariadb.stop();
  }

  /**
   * Builds the application context for the given database profile, with the log files stored under
   * the given directory.
   *
   * @param profile {@code db-postgresql} or {@code db-mariadb}
   */
  public AnnotationConfigApplicationContext buildContext(String profile, String basePath) {
    JdbcDatabaseContainer<?> container = "db-postgresql".equals(profile) ? postgres : mariadb;
    Map<String, Object> props = new HashMap<>();
    props.put("db.url", container.getJdbcUrl());
    props.put("db.username", container.getUsername());
    props.put("db.password", container.getPassword());
    props.put("logdata.storage.base-path", basePath);

    AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
    ctx.getEnvironment().setActiveProfiles(profile);
    ctx.getEnvironment()
        .getPropertySources()
        .addFirst(new MapPropertySource("integration-test", props));
    ctx.register(DatabaseTestConfig.class);
    ctx.refresh();
    return ctx;
  }

  /** Returns a JDBC template on the database of the given application context. */
  public static JdbcTemplate jdbcTemplate(ApplicationContext ctx) {
    return new JdbcTemplate(ctx.getBean(DataSource.class));
  }

  /**
   * Deletes every row of the logs index in the database of the given application context, so that a
   * test starts without any stored trace. The database of a test class is shared by its tests.
   */
  public static void deleteStoredRows(ApplicationContext ctx) {
    JdbcTemplate jdbc = jdbcTemplate(ctx);
    for (String table :
        List.of("exception_instances", "spans", "exception_hashes", "own_code_packages")) {
      jdbc.update(
          """
              DELETE
              FROM %s
              """.formatted(table));
    }
  }

  /**
   * Connects the production configuration of the data layer and of the log storage to the database
   * of the test.
   */
  @Configuration
  @EnableTransactionManagement
  @Import({
    EasyCrudConfigPostgres.class,
    EasyCrudConfigMariaDB.class,
    DataAccessConfig.class,
    LogsPersistConfig.class
  })
  static class DatabaseTestConfig {

    @Bean
    DataSource dataSource(
        @Value("${db.url}") String url,
        @Value("${db.username}") String username,
        @Value("${db.password}") String password) {
      return new DriverManagerDataSource(url, username, password);
    }

    @Bean
    SpringLiquibase springLiquibase(
        DataSource dataSource, @Value("${logdata.storage.base-path}") String basePath) {
      SpringLiquibase ret = new SpringLiquibase();
      ret.setDataSource(dataSource);
      ret.setChangeLog("classpath:/db/changelog/db.changelog-master.yaml");
      ret.setChangeLogParameters(Map.of("logdataBasePath", basePath));
      return ret;
    }

    // The application gets transaction management from Spring Boot, so it is registered here
    @Bean
    DataSourceTransactionManager transactionManager(DataSource dataSource) {
      return new DataSourceTransactionManager(dataSource);
    }
  }
}
