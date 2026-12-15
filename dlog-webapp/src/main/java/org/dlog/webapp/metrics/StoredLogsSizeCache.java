package org.dlog.webapp.metrics;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.stream.Stream;
import org.dlog.webapp.logs_persister.PersistedBytesCounter;
import org.dlog.webapp.utils.StorageSize;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Maintains an in-memory running total of allocated bytes used by stored log files. The total is
 * seeded with one recursive walk at startup, then updated when streams close and files are deleted.
 * Files still being written are not counted until their stream closes (at most about one minute
 * later); external file changes can leave the total inaccurate until the next restart. Directory
 * allocation is not included. If nobody has seeded the cache yet, the size is calculated on the
 * spot.
 */
public class StoredLogsSizeCache implements PersistedBytesCounter {
  private static final Logger log = LoggerFactory.getLogger(StoredLogsSizeCache.class);

  private final Path directory;
  private final LongSupplier clock;

  private final AtomicReference<Snapshot> snapshotRef = new AtomicReference<>();

  public StoredLogsSizeCache(String basePath, LongSupplier clock) {
    this.directory = Path.of(basePath);
    this.clock = clock;
  }

  /**
   * Seeds the stored logs size and remembers the moment of calculation.
   *
   * <p>When it runs:
   *
   * <ul>
   *   <li>Once, on the Spring scheduler thread, right after the application context has started.
   *       {@code @Scheduled} with only {@code initialDelay} and no {@code fixedRate}, {@code
   *       fixedDelay} or {@code cron} is a one-time task; it is never repeated. After the seed, the
   *       total is maintained incrementally via {@link #addPersistedBytes(long)} and {@link
   *       #subtractFreedBytes(long)}.
   *   <li>On demand from {@link #get()} if the cache has not been seeded yet: either a read arrived
   *       before the scheduled seed ran, or {@link #reset()} cleared the snapshot.
   * </ul>
   *
   * <p>Why not {@code @EventListener(ApplicationReadyEvent.class)}: such listeners run
   * synchronously on the main startup thread (the application has no {@code @EnableAsync}), so the
   * recursive walk over the whole sharded logs tree would delay reporting the application as
   * started, proportionally to the number of stored files. As a scheduled task the walk runs in the
   * background instead; any reader that comes earlier just seeds the cache itself through {@link
   * #get()}, and the {@code synchronized} modifier guarantees the walk is not performed
   * concurrently.
   */
  @Scheduled(initialDelay = 0)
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
      log.warn("Failed to seed stored logs size, reporting zero", e);
      sizeBytes = 0;
    }
    snapshotRef.set(new Snapshot(sizeBytes, clock.getAsLong()));
  }

  /**
   * @return the most recent snapshot of the stored logs size, calculating it on the spot if it has
   *     never been seeded yet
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
   * they freed this way so later clean-up runs start from the adjusted total rather than deleting
   * the same excessive amount repeatedly. No-op if the size was never seeded or {@code bytes} is
   * not positive; the reported size never goes below zero.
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

  /** Adds allocated bytes for a file that has just been closed. No-op before the initial seed. */
  @Override
  public void addPersistedBytes(long bytes) {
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
        current, new Snapshot(current.getSizeBytes() + bytes, current.getAsOfMillis())));
  }

  /** Clears the snapshot so the next read re-seeds from the current contents of the directory. */
  public void reset() {
    snapshotRef.set(null);
  }

  /**
   * Recursively sums allocated sizes of regular files in the logs directory. Directory blocks are
   * not counted, matching the running total updates on file close and deletion. Missing directory
   * is reported as zero-size. Visible for tests.
   */
  protected long calculateSize() {
    if (!Files.isDirectory(directory)) {
      return 0;
    }
    try (Stream<Path> files = Files.walk(directory)) {
      return files.filter(Files::isRegularFile).mapToLong(StorageSize::allocatedBytes).sum();
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to walk stored logs directory " + directory, e);
    }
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
