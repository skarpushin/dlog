package org.dlog.webapp.metrics;

import java.io.File;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import org.apache.commons.io.FileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Maintains in-memory cached snapshot of the total size of the stored logs directory. Recursive
 * walk of the directory may contain hundreds of thousands of files, so it is way too expensive to
 * be done per-request. Instead, the size is re-calculated on a background schedule (every {@link
 * #REFRESH_RATE_MINUTES} minutes) and consumers just read the latest snapshot along with the moment
 * of time it was calculated at. If nobody has refreshed it yet, the size is calculated on the spot
 * (that may happen only for the very first request right after application startup)
 */
public class StoredLogsSizeCache {
  private static final Logger log = LoggerFactory.getLogger(StoredLogsSizeCache.class);

  /** Interval of the background re-calculation of the stored logs size */
  public static final int REFRESH_RATE_MINUTES = 5;

  private final File directory;
  private final LongSupplier clock;

  private final AtomicReference<Snapshot> snapshotRef = new AtomicReference<>();

  public StoredLogsSizeCache(String basePath, LongSupplier clock) {
    this.directory = new File(basePath);
    this.clock = clock;
  }

  /** Re-calculates stored logs size and remembers it along with the moment of calculation */
  @Scheduled(fixedRate = REFRESH_RATE_MINUTES, timeUnit = TimeUnit.MINUTES, initialDelay = 0)
  public synchronized void refresh() {
    long sizeBytes;
    try {
      sizeBytes = calculateSize();
    } catch (Exception e) {
      Snapshot previous = snapshotRef.get();
      if (previous != null) {
        log.warn(
            "Failed to calculate stored logs size, keeping previous value of {} bytes",
            previous.getSizeBytes(),
            e);
        return;
      }
      log.warn("Failed to calculate stored logs size, reporting zero", e);
      sizeBytes = 0;
    }
    snapshotRef.set(new Snapshot(sizeBytes, clock.getAsLong()));
  }

  /**
   * @return the most recent snapshot of the stored logs size, calculating it on the spot if it has
   *     never been calculated yet
   */
  public Snapshot get() {
    Snapshot ret = snapshotRef.get();
    if (ret == null) {
      synchronized (this) {
        ret = snapshotRef.get();
        if (ret == null) {
          refresh();
          ret = snapshotRef.get();
        }
      }
    }
    return ret;
  }

  /**
   * Adjusts the cached snapshot by subtracting the given number of bytes without re-scanning the
   * directory. Consumers that delete stored logs themselves (the clean-up task) report the bytes
   * they freed this way: otherwise every run within one refresh interval would start from the same
   * stale over-the-limit size and delete the same excessive amount over and over again. No-op if
   * the size was never calculated yet or {@code bytes} is not positive; the reported size never
   * goes below zero. The next {@link #refresh()} replaces the adjusted value with a real
   * measurement anyway.
   */
  public void subtractFreedBytes(long bytes) {
    if (bytes <= 0) {
      return;
    }
    Snapshot current;
    do {
      current = snapshotRef.get();
      if (current == null) {
        return;
      }
    } while (!snapshotRef.compareAndSet(
        current,
        new Snapshot(Math.max(0, current.getSizeBytes() - bytes), current.getAsOfMillis())));
  }

  /**
   * Recursively sums sizes of all files in the logs directory. Missing directory is reported as
   * zero-size. Visible for tests
   */
  protected long calculateSize() {
    if (!directory.isDirectory()) {
      return 0;
    }
    return FileUtils.sizeOfDirectory(directory);
  }

  /**
   * Immutable snapshot of the stored logs size and the moment of time (epoch millis) it was taken
   * at
   */
  public static final class Snapshot {
    private final long sizeBytes;
    private final long asOfMillis;

    Snapshot(long sizeBytes, long asOfMillis) {
      this.sizeBytes = sizeBytes;
      this.asOfMillis = asOfMillis;
    }

    /** Total size of the stored logs, bytes */
    public long getSizeBytes() {
      return sizeBytes;
    }

    /** Epoch millis of the moment when the size was calculated, i.e.: when this value is actual */
    public long getAsOfMillis() {
      return asOfMillis;
    }
  }
}
