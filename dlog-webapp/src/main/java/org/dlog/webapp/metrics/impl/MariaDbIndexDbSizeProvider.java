package org.dlog.webapp.metrics.impl;

import org.dlog.webapp.metrics.IndexDbSizeProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Queries the logs index DB size from the MySQL/MariaDB {@code information_schema}, e.g. for the
 * {@code db-mariadb} profile.
 */
public class MariaDbIndexDbSizeProvider implements IndexDbSizeProvider {
  private static final Logger log = LoggerFactory.getLogger(MariaDbIndexDbSizeProvider.class);

  public static final String QUERY_INDEX_DB_SIZE =
      "SELECT COALESCE(SUM(data_length + index_length), 0) FROM information_schema.tables"
          + " WHERE table_schema = DATABASE()";

  private final JdbcTemplate jdbcTemplate;

  public MariaDbIndexDbSizeProvider(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  @Override
  public long getIndexDbSizeBytes() {
    try {
      Long ret = jdbcTemplate.queryForObject(QUERY_INDEX_DB_SIZE, Long.class);
      return ret == null ? -1 : ret;
    } catch (DataAccessException e) {
      log.warn("Failed to query index DB size", e);
      return -1;
    }
  }
}
