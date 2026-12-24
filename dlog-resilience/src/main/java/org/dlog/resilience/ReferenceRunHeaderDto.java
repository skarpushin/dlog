package org.dlog.resilience;

/**
 * Represents the header record of the reference file.
 *
 * <p>It is the first line of the file and describes the run, including its identity, start time,
 * resolved random seed and the generation parameters that produced the data.
 */
public class ReferenceRunHeaderDto {
  private String recordType = "run";
  private int formatVersion = 1;
  private String runId;
  private String startedAt;
  private long seed;
  private String host;
  private int port;
  private int threads;
  private double durationHours;
  private int traces;
  private int maxEvents;
  private int maxMessageBytes;
  private double exceptionRate;

  public String getRecordType() {
    return recordType;
  }

  public int getFormatVersion() {
    return formatVersion;
  }

  public String getRunId() {
    return runId;
  }

  public void setRunId(String runId) {
    this.runId = runId;
  }

  public String getStartedAt() {
    return startedAt;
  }

  public void setStartedAt(String startedAt) {
    this.startedAt = startedAt;
  }

  public long getSeed() {
    return seed;
  }

  public void setSeed(long seed) {
    this.seed = seed;
  }

  public String getHost() {
    return host;
  }

  public void setHost(String host) {
    this.host = host;
  }

  public int getPort() {
    return port;
  }

  public void setPort(int port) {
    this.port = port;
  }

  public int getThreads() {
    return threads;
  }

  public void setThreads(int threads) {
    this.threads = threads;
  }

  public double getDurationHours() {
    return durationHours;
  }

  public void setDurationHours(double durationHours) {
    this.durationHours = durationHours;
  }

  public int getTraces() {
    return traces;
  }

  public void setTraces(int traces) {
    this.traces = traces;
  }

  public int getMaxEvents() {
    return maxEvents;
  }

  public void setMaxEvents(int maxEvents) {
    this.maxEvents = maxEvents;
  }

  public int getMaxMessageBytes() {
    return maxMessageBytes;
  }

  public void setMaxMessageBytes(int maxMessageBytes) {
    this.maxMessageBytes = maxMessageBytes;
  }

  public double getExceptionRate() {
    return exceptionRate;
  }

  public void setExceptionRate(double exceptionRate) {
    this.exceptionRate = exceptionRate;
  }
}
