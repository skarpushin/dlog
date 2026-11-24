package org.dlog.webapp.metrics.impl;

import org.dlog.webapp.metrics.IndexDbSizeProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** Queries logs index DB size from PostgreSQL, e.g.: for profile {@code db-postgresql} */
public class PostgresIndexDbSizeProvider implements IndexDbSizeProvider {
  private static final Logger log = LoggerFactory.getLogger(PostgresIndexDbSizeProvider.class);

  public static final String QUERY_INDEX_DB_SIZE = "SELECT pg_database_size(current_database())";

  private final JdbcTemplate jdbcTemplate;

  public PostgresIndexDbSizeProvider(JdbcTemplate jdbcTemplate) {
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
