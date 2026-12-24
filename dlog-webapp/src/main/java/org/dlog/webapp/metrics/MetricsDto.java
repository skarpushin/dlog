package org.dlog.webapp.metrics;

/** Represents a snapshot of the application metrics displayed on the metrics page. */
public class MetricsDto {
  /** Holds the total count of span rows present in the DB. */
  private long spansCount;

  /** Holds the total size in bytes of all logs data stored on disk. */
  private long storedLogsSizeBytes;

  /**
   * Holds the epoch millis of the moment when {@code storedLogsSizeBytes} was calculated; {@code
   * null} when unknown.
   */
  private Long storedLogsSizeAtMillis;

  /**
   * Holds the size in bytes occupied by the logs index database. A negative value means it was not
   * determined.
   */
  private long indexDbSizeBytes;

  /**
   * Holds the product name of the database serving the logs index, e.g. "PostgreSQL" or "MariaDB".
   */
  private String databaseProductName;

  /**
   * Holds the epoch millis of the oldest trace available; {@code null} when there are no traces.
   */
  private Long oldestTraceAt;

  /** Holds the count of log events received during the last 5 minutes. */
  private long eventsCountLast5Minutes;

  /** Holds the count of log events received during the last 30 minutes. */
  private long eventsCountLast30Minutes;

  /** Holds the average count of log events per second accounted during the last 5 minutes. */
  private double eventsPerSecondLast5Minutes;

  /** Holds the average count of log events per second accounted during the last 30 minutes. */
  private double eventsPerSecondLast30Minutes;

  public long getSpansCount() {
    return spansCount;
  }

  public void setSpansCount(long spansCount) {
    this.spansCount = spansCount;
  }

  public long getStoredLogsSizeBytes() {
    return storedLogsSizeBytes;
  }

  public void setStoredLogsSizeBytes(long storedLogsSizeBytes) {
    this.storedLogsSizeBytes = storedLogsSizeBytes;
  }

  public Long getStoredLogsSizeAtMillis() {
    return storedLogsSizeAtMillis;
  }

  public void setStoredLogsSizeAtMillis(Long storedLogsSizeAtMillis) {
    this.storedLogsSizeAtMillis = storedLogsSizeAtMillis;
  }

  public long getIndexDbSizeBytes() {
    return indexDbSizeBytes;
  }

  public void setIndexDbSizeBytes(long indexDbSizeBytes) {
    this.indexDbSizeBytes = indexDbSizeBytes;
  }

  public String getDatabaseProductName() {
    return databaseProductName;
  }

  public void setDatabaseProductName(String databaseProductName) {
    this.databaseProductName = databaseProductName;
  }

  public Long getOldestTraceAt() {
    return oldestTraceAt;
  }

  public void setOldestTraceAt(Long oldestTraceAt) {
    this.oldestTraceAt = oldestTraceAt;
  }

  public long getEventsCountLast5Minutes() {
    return eventsCountLast5Minutes;
  }

  public void setEventsCountLast5Minutes(long eventsCountLast5Minutes) {
    this.eventsCountLast5Minutes = eventsCountLast5Minutes;
  }

  public long getEventsCountLast30Minutes() {
    return eventsCountLast30Minutes;
  }

  public void setEventsCountLast30Minutes(long eventsCountLast30Minutes) {
    this.eventsCountLast30Minutes = eventsCountLast30Minutes;
  }

  public double getEventsPerSecondLast5Minutes() {
    return eventsPerSecondLast5Minutes;
  }

  public void setEventsPerSecondLast5Minutes(double eventsPerSecondLast5Minutes) {
    this.eventsPerSecondLast5Minutes = eventsPerSecondLast5Minutes;
  }

  public double getEventsPerSecondLast30Minutes() {
    return eventsPerSecondLast30Minutes;
  }

  public void setEventsPerSecondLast30Minutes(double eventsPerSecondLast30Minutes) {
    this.eventsPerSecondLast30Minutes = eventsPerSecondLast30Minutes;
  }
}
