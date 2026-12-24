package org.dlog.webapp.metrics;

/**
 * Represents the stored logs size at the moment when it was calculated. The cache replaces the
 * snapshot as a whole and never changes a published one. An instance can be assembled through the
 * {@link Builder}.
 */
public class StoredLogsSizeSnapshot {
  /** Holds the total size in bytes of the stored logs. */
  private long sizeBytes;

  /**
   * Holds the epoch millis of the moment when the size was calculated, i.e. the moment when this
   * value is actual.
   */
  private long asOfMillis;

  public long getSizeBytes() {
    return sizeBytes;
  }

  public void setSizeBytes(long sizeBytes) {
    this.sizeBytes = sizeBytes;
  }

  public long getAsOfMillis() {
    return asOfMillis;
  }

  public void setAsOfMillis(long asOfMillis) {
    this.asOfMillis = asOfMillis;
  }

  /**
   * Assembles a {@link StoredLogsSizeSnapshot}. Its size and the moment of the size are {@code 0}
   * unless the builder sets them.
   */
  public static class Builder {
    private final StoredLogsSizeSnapshot snapshot = new StoredLogsSizeSnapshot();

    public Builder sizeBytes(long sizeBytes) {
      snapshot.setSizeBytes(sizeBytes);
      return this;
    }

    public Builder asOfMillis(long asOfMillis) {
      snapshot.setAsOfMillis(asOfMillis);
      return this;
    }

    /**
     * @return the assembled snapshot
     */
    public StoredLogsSizeSnapshot build() {
      return snapshot;
    }
  }
}
