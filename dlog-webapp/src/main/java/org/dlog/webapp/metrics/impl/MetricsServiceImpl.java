package org.dlog.webapp.metrics.impl;

import javax.sql.DataSource;
import org.dlog.webapp.metrics.IndexDbSizeProvider;
import org.dlog.webapp.metrics.LogEventsRateCounter;
import org.dlog.webapp.metrics.MetricsDto;
import org.dlog.webapp.metrics.MetricsService;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.dlog.webapp.metrics.StoredLogsSizeSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcUtils;

/**
 * Collects metrics as described in {@link MetricsService#getMetrics()}. The spans count and the
 * oldest trace are simple DB aggregates, and the index DB size is provided by the dialect-specific
 * {@link IndexDbSizeProvider} bean.
 */
public class MetricsServiceImpl implements MetricsService {
  private static final Logger log = LoggerFactory.getLogger(MetricsServiceImpl.class);

  public static final String QUERY_SPANS_COUNT = "SELECT COUNT(*) FROM spans";
  public static final String QUERY_OLDEST_TRACE = "SELECT MIN(started_at) FROM spans";

  private final DataSource dataSource;
  private final StoredLogsSizeCache storedLogsSizeCache;
  private final LogEventsRateCounter logEventsRateCounter;
  private final IndexDbSizeProvider indexDbSizeProvider;
  private final JdbcTemplate jdbcTemplate;

  public MetricsServiceImpl(
      DataSource dataSource,
      StoredLogsSizeCache storedLogsSizeCache,
      LogEventsRateCounter logEventsRateCounter,
      IndexDbSizeProvider indexDbSizeProvider) {
    this.dataSource = dataSource;
    this.storedLogsSizeCache = storedLogsSizeCache;
    this.logEventsRateCounter = logEventsRateCounter;
    this.indexDbSizeProvider = indexDbSizeProvider;
    this.jdbcTemplate = new JdbcTemplate(dataSource);
  }

  @Override
  public MetricsDto getMetrics() {
    MetricsDto ret = new MetricsDto();

    ret.setSpansCount(querySpansCount());
    ret.setOldestTraceAt(queryOldestTraceAt());
    StoredLogsSizeSnapshot storedLogsSize = storedLogsSizeCache.get();
    ret.setStoredLogsSizeBytes(storedLogsSize.getSizeBytes());
    ret.setStoredLogsSizeAtMillis(storedLogsSize.getAsOfMillis());
    ret.setDatabaseProductName(getDatabaseProductName());
    ret.setIndexDbSizeBytes(queryIndexDbSize());

    ret.setEventsCountLast5Minutes(logEventsRateCounter.countInLast5Minutes());
    ret.setEventsCountLast30Minutes(logEventsRateCounter.countInLast30Minutes());
    ret.setEventsPerSecondLast5Minutes(logEventsRateCounter.eventsPerSecondInLast5Minutes());
    ret.setEventsPerSecondLast30Minutes(logEventsRateCounter.eventsPerSecondInLast30Minutes());

    return ret;
  }

  private long querySpansCount() {
    Long ret = jdbcTemplate.queryForObject(QUERY_SPANS_COUNT, Long.class);
    return ret == null ? 0 : ret;
  }

  private Long queryOldestTraceAt() {
    return jdbcTemplate.queryForObject(QUERY_OLDEST_TRACE, Long.class);
  }

  /**
   * Returns the name of the database product, or {@code null} when it cannot be obtained. The name
   * only labels a value on the metrics page, so a failure to obtain it is logged and the page still
   * shows the rest of the metrics.
   */
  private String getDatabaseProductName() {
    try {
      return JdbcUtils.extractDatabaseMetaData(
          dataSource, java.sql.DatabaseMetaData::getDatabaseProductName);
    } catch (Exception e) {
      log.warn("Failed to obtain database product name", e);
      return null;
    }
  }

  /**
   * Returns the index DB size in bytes, or a negative value when it cannot be determined, e.g. when
   * no dialect-specific {@link IndexDbSizeProvider} bean is configured.
   */
  private long queryIndexDbSize() {
    if (indexDbSizeProvider == null) {
      return -1;
    }
    return indexDbSizeProvider.getIndexDbSizeBytes();
  }
}
