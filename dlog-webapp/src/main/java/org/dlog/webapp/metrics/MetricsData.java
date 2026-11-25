package org.dlog.webapp.metrics;

/** Snapshot of application metrics displayed on the metrics page */
public class MetricsData {
  /** Amount of distinct traces present in DB */
  private long tracesCount;

  /** Total size of all logs data stored on disk, bytes */
  private long storedLogsSizeBytes;

  /**
   * Epoch millis of the moment when {@code storedLogsSizeBytes} was calculated, null when unknown
   */
  private Long storedLogsSizeAtMillis;

  /** Size occupied by the logs index database, bytes. Negative value means it was not determined */
  private long indexDbSizeBytes;

  /** Product name of the database serving logs index, e.g.: "PostgreSQL", "MariaDB" */
  private String databaseProductName;

  /** Epoch millis of the oldest trace available, null when there are no traces */
  private Long oldestTraceAt;

  /** Count of log events received during the last 5 minutes */
  private long eventsCountLast5Minutes;

  /** Count of log events received during the last 30 minutes */
  private long eventsCountLast30Minutes;

  /** Average count of log events per second accounted during the last 5 minutes */
  private double eventsPerSecondLast5Minutes;

  /** Average count of log events per second accounted during the last 30 minutes */
  private double eventsPerSecondLast30Minutes;

  public long getTracesCount() {
    return tracesCount;
  }

  public void setTracesCount(long tracesCount) {
    this.tracesCount = tracesCount;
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
