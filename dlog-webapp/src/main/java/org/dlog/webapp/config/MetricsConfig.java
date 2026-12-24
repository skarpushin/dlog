package org.dlog.webapp.config;

import javax.sql.DataSource;
import org.dlog.webapp.metrics.IndexDbSizeProvider;
import org.dlog.webapp.metrics.LogEventsRateCounter;
import org.dlog.webapp.metrics.MetricsService;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.dlog.webapp.metrics.impl.MariaDbIndexDbSizeProvider;
import org.dlog.webapp.metrics.impl.MetricsServiceImpl;
import org.dlog.webapp.metrics.impl.PostgresIndexDbSizeProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Provides the metrics of the application, including the size of the logs index database, which is
 * queried by the provider of the database dialect in use.
 */
@Configuration
public class MetricsConfig {

  @Bean
  MetricsService metricsService(
      DataSource dataSource,
      StoredLogsSizeCache storedLogsSizeCache,
      LogEventsRateCounter logEventsRateCounter,
      ObjectProvider<IndexDbSizeProvider> indexDbSizeProvider) {
    return new MetricsServiceImpl(
        dataSource,
        storedLogsSizeCache,
        logEventsRateCounter,
        indexDbSizeProvider.getIfAvailable());
  }

  @Bean
  @Profile("db-postgresql")
  IndexDbSizeProvider postgresIndexDbSizeProvider(DataSource dataSource) {
    return new PostgresIndexDbSizeProvider(new JdbcTemplate(dataSource));
  }

  @Bean
  @Profile("db-mariadb")
  IndexDbSizeProvider mariaDbIndexDbSizeProvider(DataSource dataSource) {
    return new MariaDbIndexDbSizeProvider(new JdbcTemplate(dataSource));
  }
}
