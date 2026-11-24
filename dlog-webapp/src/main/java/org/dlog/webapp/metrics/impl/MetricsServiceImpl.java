package org.dlog.webapp.metrics.impl;

import java.io.File;
import javax.sql.DataSource;
import org.apache.commons.io.FileUtils;
import org.dlog.webapp.metrics.IndexDbSizeProvider;
import org.dlog.webapp.metrics.LogEventsRateCounter;
import org.dlog.webapp.metrics.MetricsData;
import org.dlog.webapp.metrics.MetricsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcUtils;

/**
 * Collects metrics on request. Traces metrics are cheap DB aggregates, stored logs size is a
 * recursive directory walk, index DB size is provided by dialect-specific {@link
 * IndexDbSizeProvider} bean. Events rate is taken from {@link LogEventsRateCounter} which is
 * maintained in real-time
 */
public class MetricsServiceImpl implements MetricsService {
  private static final Logger log = LoggerFactory.getLogger(MetricsServiceImpl.class);

  public static final String QUERY_TRACES_COUNT = "SELECT COUNT(DISTINCT trace_id) FROM spans";
  public static final String QUERY_OLDEST_TRACE = "SELECT MIN(started_at) FROM spans";

  private final DataSource dataSource;
  private final String logDataBasePath;
  private final LogEventsRateCounter logEventsRateCounter;
  private final IndexDbSizeProvider indexDbSizeProvider;
  private final JdbcTemplate jdbcTemplate;

  public MetricsServiceImpl(
      DataSource dataSource,
      String logDataBasePath,
      LogEventsRateCounter logEventsRateCounter,
      IndexDbSizeProvider indexDbSizeProvider) {
    this.dataSource = dataSource;
    this.logDataBasePath = logDataBasePath;
    this.logEventsRateCounter = logEventsRateCounter;
    this.indexDbSizeProvider = indexDbSizeProvider;
    this.jdbcTemplate = new JdbcTemplate(dataSource);
  }

  @Override
  public MetricsData getMetrics() {
    MetricsData ret = new MetricsData();

    ret.setTracesCount(queryTracesCount());
    ret.setOldestTraceAt(queryOldestTraceAt());
    ret.setStoredLogsSizeBytes(getStoredLogsSizeBytes());
    ret.setDatabaseProductName(getDatabaseProductName());
    ret.setIndexDbSizeBytes(queryIndexDbSize());

    ret.setEventsCountLast5Minutes(logEventsRateCounter.countInLast5Minutes());
    ret.setEventsCountLast30Minutes(logEventsRateCounter.countInLast30Minutes());
    ret.setEventsPerSecondLast5Minutes(logEventsRateCounter.eventsPerSecondInLast5Minutes());
    ret.setEventsPerSecondLast30Minutes(logEventsRateCounter.eventsPerSecondInLast30Minutes());

    return ret;
  }

  private long queryTracesCount() {
    Long ret = jdbcTemplate.queryForObject(QUERY_TRACES_COUNT, Long.class);
    return ret == null ? 0 : ret;
  }

  private Long queryOldestTraceAt() {
    return jdbcTemplate.queryForObject(QUERY_OLDEST_TRACE, Long.class);
  }

  private long getStoredLogsSizeBytes() {
    File logsDir = new File(logDataBasePath);
    if (!logsDir.isDirectory()) {
      return 0;
    }
    try {
      return FileUtils.sizeOfDirectory(logsDir);
    } catch (Exception e) {
      log.warn("Failed to calculate size of logs dir: " + logsDir.getAbsolutePath(), e);
      return 0;
    }
  }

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
   * @return index DB size in bytes or negative value when it cannot be determined, e.g.: when no
   *     dialect-specific {@link IndexDbSizeProvider} bean is configured
   */
  private long queryIndexDbSize() {
    if (indexDbSizeProvider == null) {
      return -1;
    }
    return indexDbSizeProvider.getIndexDbSizeBytes();
  }
}
