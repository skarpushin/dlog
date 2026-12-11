package org.dlog.webapp.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import liquibase.changelog.ChangeLogParameters;
import liquibase.changelog.DatabaseChangeLog;
import liquibase.parser.ChangeLogParserFactory;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.ResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;

class DatabaseMigrationConfigTest {

  private static final String MASTER_CHANGELOG = "db/changelog/db.changelog-master.yaml";

  @Test
  void masterChangelogParsesAllChangesets() throws Exception {
    ResourceAccessor resourceAccessor = new ClassLoaderResourceAccessor();

    DatabaseChangeLog changeLog =
        ChangeLogParserFactory.getInstance()
            .getParser(MASTER_CHANGELOG, resourceAccessor)
            .parse(MASTER_CHANGELOG, new ChangeLogParameters(), resourceAccessor);

    assertEquals(5, changeLog.getChangeSets().size());
  }

  @Test
  void masterChangelogIncludesSchemaFilesInOrder() throws IOException {
    String master = readMasterResource();
    List<String> includes =
        List.of(
            "changes/001-create-schema.yaml",
            "changes/002-add-no-trace-id.yaml",
            "changes/003-add-search-indexes.yaml",
            "changes/004-add-tenant-id.yaml");

    int previousPosition = -1;
    for (String include : includes) {
      int currentPosition = master.indexOf(include);
      assertTrue(currentPosition > previousPosition, "Missing or out-of-order include: " + include);
      previousPosition = currentPosition;
    }
    assertTrue(master.contains("objectQuotingStrategy: QUOTE_ONLY_RESERVED_WORDS"));
  }

  @Test
  void dataAccessProfilesSelectDifferentSqlDialects() {
    Profile mariadbProfile = EasyCrudConfigMariaDB.class.getAnnotation(Profile.class);
    Profile postgresqlProfile = EasyCrudConfigPostgres.class.getAnnotation(Profile.class);

    assertNotNull(mariadbProfile);
    assertEquals("db-mariadb", mariadbProfile.value()[0]);
    assertNotNull(postgresqlProfile);
    assertEquals("db-postgresql", postgresqlProfile.value()[0]);
  }

  private static String readMasterResource() throws IOException {
    return readResource(MASTER_CHANGELOG);
  }

  private static String readResource(String resourceName) throws IOException {
    try (InputStream inputStream =
        DatabaseMigrationConfigTest.class.getClassLoader().getResourceAsStream(resourceName)) {
      assertNotNull(inputStream, "Missing resource: " + resourceName);
      return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
