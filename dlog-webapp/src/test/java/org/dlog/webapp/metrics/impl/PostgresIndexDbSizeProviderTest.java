package org.dlog.webapp.metrics.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

public class PostgresIndexDbSizeProviderTest {

  private JdbcTemplate jdbcTemplate;
  private PostgresIndexDbSizeProvider provider;

  @BeforeEach
  public void setUp() {
    jdbcTemplate = mock(JdbcTemplate.class);
    provider = new PostgresIndexDbSizeProvider(jdbcTemplate);
  }

  @Test
  public void testReturnsSizeReportedByDb() {
    when(jdbcTemplate.queryForObject(PostgresIndexDbSizeProvider.QUERY_INDEX_DB_SIZE, Long.class))
        .thenReturn(123_456_789L);

    assertEquals(123_456_789L, provider.getIndexDbSizeBytes());
  }

  @Test
  public void testNullResultIsReportedAsNotDetermined() {
    when(jdbcTemplate.queryForObject(PostgresIndexDbSizeProvider.QUERY_INDEX_DB_SIZE, Long.class))
        .thenReturn(null);

    assertEquals(-1, provider.getIndexDbSizeBytes());
  }

  @Test
  public void testQueryFailureIsReportedAsNotDetermined() {
    when(jdbcTemplate.queryForObject(PostgresIndexDbSizeProvider.QUERY_INDEX_DB_SIZE, Long.class))
        .thenThrow(new DataAccessResourceFailureException("db is down"));

    assertEquals(-1, provider.getIndexDbSizeBytes());
  }
}
