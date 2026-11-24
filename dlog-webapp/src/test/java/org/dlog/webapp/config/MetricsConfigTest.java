package org.dlog.webapp.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import javax.sql.DataSource;
import org.dlog.webapp.metrics.IndexDbSizeProvider;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;

class MetricsConfigTest {

  @Test
  void postgresIndexDbSizeProviderIsEnabledOnlyForPostgresProfile() throws NoSuchMethodException {
    Profile profile =
        ServicesConfig.class
            .getDeclaredMethod("postgresIndexDbSizeProvider", DataSource.class)
            .getAnnotation(Profile.class);

    assertNotNull(profile);
    assertEquals("db-postgresql", profile.value()[0]);
  }

  @Test
  void mariaDbIndexDbSizeProviderIsEnabledOnlyForMariaDbProfile() throws NoSuchMethodException {
    Profile profile =
        ServicesConfig.class
            .getDeclaredMethod("mariaDbIndexDbSizeProvider", DataSource.class)
            .getAnnotation(Profile.class);

    assertNotNull(profile);
    assertEquals("db-mariadb", profile.value()[0]);
  }

  @Test
  void providerBeanMethodsReturnCommonIndexDbSizeProviderType() throws NoSuchMethodException {
    assertEquals(
        IndexDbSizeProvider.class,
        ServicesConfig.class
            .getDeclaredMethod("postgresIndexDbSizeProvider", DataSource.class)
            .getReturnType());
    assertEquals(
        IndexDbSizeProvider.class,
        ServicesConfig.class
            .getDeclaredMethod("mariaDbIndexDbSizeProvider", DataSource.class)
            .getReturnType());
  }
}
