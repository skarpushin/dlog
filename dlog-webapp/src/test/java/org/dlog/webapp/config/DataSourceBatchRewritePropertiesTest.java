package org.dlog.webapp.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.dlog.webapp.db.dao.SpanRowDao;
import org.dlog.webapp.db.dao.SpanRowDaoImpl;
import org.dlog.webapp.db.dao.SpanRowParameterSourceBuilder;
import org.dlog.webapp.db.rows.SpanRow;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Checks what the drivers make of a JDBC batch on the data source which Spring Boot builds from the
 * shipped {@code application.properties}. The span row batch of {@link SpanRowDao#createAll(List)}
 * is written through that data source on the real schema, and the statements which arrive at the
 * database are counted on the server: {@code pg_stat_statements} on PostgreSQL and the general log
 * on MariaDB.
 *
 * <p>The PostgreSQL driver sends a batch as one multi-row statement only when it is told to by the
 * {@code reWriteBatchedInserts} connection property, which the property file sets. The MariaDB
 * driver sends it as one statement either way, so no property of its own is set for it, and it must
 * accept the PostgreSQL property without complaint.
 *
 * <p>The class is skipped automatically when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class DataSourceBatchRewritePropertiesTest {

  private static final String DB_PASSWORD = "dlog-it-password";

  private static final int ROWS_PER_BATCH = 3;

  /** Matches a value tuple which follows another one, as a statement with several rows has. */
  private static final Pattern SEVERAL_VALUE_TUPLES = Pattern.compile("\\)\\s*,\\s*\\(");

  @Container
  private static final PostgreSQLContainer<?> POSTGRES =
      new PostgreSQLContainer<>(DockerImageName.parse("postgres:17.4-alpine"))
          .withDatabaseName("dlog")
          .withUsername("dlog")
          .withPassword(DB_PASSWORD)
          .withCommand("postgres", "-c", "shared_preload_libraries=pg_stat_statements");

  @Container
  private static final MariaDBContainer<?> MARIADB =
      new MariaDBContainer<>(DockerImageName.parse("mariadb:11.4.5"))
          .withDatabaseName("dlog")
          .withUsername("dlog")
          .withPassword(DB_PASSWORD);

  @BeforeAll
  static void createSchema() throws Exception {
    for (JdbcDatabaseContainer<?> container : List.of(POSTGRES, MARIADB)) {
      try (Connection connection =
          DriverManager.getConnection(
              container.getJdbcUrl(), container.getUsername(), container.getPassword())) {
        new Liquibase(
                "db/changelog/db.changelog-master.yaml",
                new ClassLoaderResourceAccessor(),
                new JdbcConnection(connection))
            .update(new Contexts(), new LabelExpression());
      }
    }
  }

  @Test
  void postgresDriverSendsSpanRowBatchAsMultiRowStatements() {
    withDataSource(
        POSTGRES,
        "db-postgresql",
        dataSource -> {
          JdbcTemplate jdbc = new JdbcTemplate(dataSource);
          assertEquals(
              "true",
              dataSource.getDataSourceProperties().getProperty("reWriteBatchedInserts"),
              "the property of the shipped property file must reach the driver");
          // GIVEN no statement is counted yet
          jdbc.execute("CREATE EXTENSION IF NOT EXISTS pg_stat_statements");
          jdbc.execute("SELECT pg_stat_statements_reset()");

          // WHEN three span rows are written with one batch
          spanRowDao(dataSource).createAll(spanRows());

          // THEN the rows are stored, and the driver sent them in fewer statements than rows, at
          // least one of which carried several rows
          assertEquals(ROWS_PER_BATCH, countRows(jdbc, "spans"));
          List<Map<String, Object>> insertStatements =
              jdbc.queryForList(
                  """
                      SELECT calls, query
                      FROM pg_stat_statements
                      WHERE query ILIKE 'INSERT INTO spans%'
                      """);
          long statementCount =
              insertStatements.stream()
                  .mapToLong(statement -> ((Number) statement.get("calls")).longValue())
                  .sum();
          assertTrue(
              statementCount < ROWS_PER_BATCH,
              "the driver must send the batch in fewer statements than rows, but sent "
                  + statementCount
                  + " statements: "
                  + insertStatements);
          assertTrue(
              insertStatements.stream()
                  .anyMatch(
                      statement ->
                          SEVERAL_VALUE_TUPLES
                              .matcher(String.valueOf(statement.get("query")))
                              .find()),
              "one of the statements must carry several rows, but the statements are "
                  + insertStatements);
        });
  }

  @Test
  void mariadbDriverSendsSpanRowBatchAsOneStatement() {
    withDataSource(
        MARIADB,
        "db-mariadb",
        dataSource -> {
          JdbcTemplate jdbc = new JdbcTemplate(dataSource);
          // GIVEN no span row is stored, and the general log records what arrives
          jdbc.update("DELETE FROM spans");
          executeAsRoot("SET GLOBAL log_output = 'TABLE'", "SET GLOBAL general_log = 'ON'");
          try {
            // WHEN three span rows are written with one batch
            spanRowDao(dataSource).createAll(spanRows());
          } finally {
            executeAsRoot("SET GLOBAL general_log = 'OFF'");
          }

          // THEN the rows are stored, and the driver sent them as one statement
          assertEquals(ROWS_PER_BATCH, countRows(jdbc, "spans"));
          assertEquals(
              1,
              generalLogInsertsIntoSpans().size(),
              "the driver must send the batch as one statement, but the general log holds "
                  + generalLogInsertsIntoSpans());
        });
  }

  /**
   * Runs the given check against the data source which Spring Boot builds from the shipped {@code
   * application.properties} for the given database.
   */
  private static void withDataSource(
      JdbcDatabaseContainer<?> container, String profile, Consumer<HikariDataSource> check) {
    new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
        .withPropertyValues(
            "spring.profiles.active=" + profile,
            "spring.datasource.url=" + container.getJdbcUrl(),
            "spring.datasource.username=" + container.getUsername(),
            "spring.datasource.password=" + container.getPassword())
        .withInitializer(DataSourceBatchRewritePropertiesTest::addShippedProperties)
        .run(context -> check.accept(context.getBean(HikariDataSource.class)));
  }

  /** Adds the shipped property file as the last property source, where Spring Boot puts it. */
  private static void addShippedProperties(ConfigurableApplicationContext context) {
    try {
      context
          .getEnvironment()
          .getPropertySources()
          .addLast(new ResourcePropertySource("classpath:application.properties"));
    } catch (IOException e) {
      throw new IllegalStateException("The application properties file cannot be read", e);
    }
  }

  /** Returns the span row DAO wired like the production one, on the given data source. */
  private static SpanRowDao spanRowDao(HikariDataSource dataSource) {
    return new SpanRowDaoImpl(
        dataSource,
        new SpanRowParameterSourceBuilder(),
        new DataSourceTransactionManager(dataSource));
  }

  /**
   * Returns span rows of as many short traces as one batch holds, with every optional column null.
   */
  private static List<SpanRow> spanRows() {
    List<SpanRow> ret = new ArrayList<>();
    for (int i = 1; i <= ROWS_PER_BATCH; i++) {
      SpanRow row = new SpanRow();
      row.setId("span" + i);
      row.setTraceId("trace" + i);
      row.setStartedAt(1_700_000_000_000L + i);
      row.setFinishedAt(1_700_000_000_000L + i);
      row.setServiceName("batch-probe");
      row.setServiceVersion("1.0");
      ret.add(row);
    }
    return ret;
  }

  private static int countRows(JdbcTemplate jdbc, String table) {
    return jdbc.queryForObject(
        """
            SELECT COUNT(*)
            FROM %s
            """.formatted(table),
        Integer.class);
  }

  /** Returns the statements of the general log which inserted into the {@code spans} table. */
  private static List<String> generalLogInsertsIntoSpans() {
    org.testcontainers.containers.Container.ExecResult result =
        executeAsRoot(
            "SELECT CONCAT(command_type, ' ', CONVERT(argument USING utf8mb4)) FROM mysql.general_log"
                + " WHERE command_type IN ('Query', 'Execute') AND argument LIKE 'INSERT INTO spans%'");
    return result.getStdout().lines().filter(line -> !line.isBlank()).collect(Collectors.toList());
  }

  /** Runs the given statements, joined with semicolons, in the MariaDB client of the container. */
  private static org.testcontainers.containers.Container.ExecResult executeAsRoot(
      String... statements) {
    String sql = String.join("; ", statements);
    try {
      org.testcontainers.containers.Container.ExecResult result =
          MARIADB.execInContainer("mariadb", "-N", "-B", "-uroot", "-p" + DB_PASSWORD, "-e", sql);
      assertEquals(
          0, result.getExitCode(), "the statement must run: " + sql + " -> " + result.getStderr());
      return result;
    } catch (IOException | InterruptedException e) {
      throw new IllegalStateException("The MariaDB client of the container cannot be run", e);
    }
  }
}
