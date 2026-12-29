package org.dlog.webapp.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import liquibase.changelog.ChangeLogParameters;
import liquibase.changelog.ChangeSet;
import liquibase.changelog.DatabaseChangeLog;
import liquibase.parser.ChangeLogParserFactory;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.ResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;
import org.springframework.util.StringUtils;

class DatabaseMigrationConfigTest {

  private static final String MASTER_CHANGELOG = "db/changelog/db.changelog-master.yaml";

  @Test
  void masterChangelogParsesAllChangesets() throws Exception {
    // WHEN: the master changelog is parsed
    DatabaseChangeLog changeLog = parseMasterChangelog();

    // THEN: the whole schema is created by the single script, which runs on an empty database only
    List<String> expectedIds = List.of("001-create-schema");
    assertEquals(expectedIds, changeLog.getChangeSets().stream().map(ChangeSet::getId).toList());
  }

  @Test
  void changesetsCarryNoComments() throws Exception {
    // WHEN: the master changelog is parsed
    DatabaseChangeLog changeLog = parseMasterChangelog();

    // THEN: no changeset carries a comment, which the binding rules forbid in migration scripts
    List<String> commentedIds =
        changeLog.getChangeSets().stream()
            .filter(changeset -> StringUtils.hasText(changeset.getComments()))
            .map(ChangeSet::getId)
            .toList();
    assertEquals(List.of(), commentedIds);
  }

  @Test
  void masterChangelogIncludesTheSchemaScript() throws IOException {
    String master = readMasterResource();

    assertTrue(master.contains("file: changes/001.yaml"), "Missing include of the schema script");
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

  private static DatabaseChangeLog parseMasterChangelog() throws Exception {
    ResourceAccessor resourceAccessor = new ClassLoaderResourceAccessor();
    return ChangeLogParserFactory.getInstance()
        .getParser(MASTER_CHANGELOG, resourceAccessor)
        .parse(MASTER_CHANGELOG, new ChangeLogParameters(), resourceAccessor);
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
