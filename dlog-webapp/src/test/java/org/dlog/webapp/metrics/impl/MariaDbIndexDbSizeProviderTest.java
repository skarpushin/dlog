package org.dlog.webapp.metrics.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

public class MariaDbIndexDbSizeProviderTest {

  private JdbcTemplate jdbcTemplate;
  private MariaDbIndexDbSizeProvider provider;

  @BeforeEach
  public void setUp() {
    jdbcTemplate = mock(JdbcTemplate.class);
    provider = new MariaDbIndexDbSizeProvider(jdbcTemplate);
  }

  @Test
  public void testReturnsSizeReportedByDb() {
    when(jdbcTemplate.queryForObject(MariaDbIndexDbSizeProvider.QUERY_INDEX_DB_SIZE, Long.class))
        .thenReturn(987_654_321L);

    assertEquals(987_654_321L, provider.getIndexDbSizeBytes());
  }

  @Test
  public void testNullResultIsReportedAsNotDetermined() {
    when(jdbcTemplate.queryForObject(MariaDbIndexDbSizeProvider.QUERY_INDEX_DB_SIZE, Long.class))
        .thenReturn(null);

    assertEquals(-1, provider.getIndexDbSizeBytes());
  }

  @Test
  public void testQueryFailureIsReportedAsNotDetermined() {
    when(jdbcTemplate.queryForObject(MariaDbIndexDbSizeProvider.QUERY_INDEX_DB_SIZE, Long.class))
        .thenThrow(new DataAccessResourceFailureException("db is down"));

    assertEquals(-1, provider.getIndexDbSizeBytes());
  }
}
