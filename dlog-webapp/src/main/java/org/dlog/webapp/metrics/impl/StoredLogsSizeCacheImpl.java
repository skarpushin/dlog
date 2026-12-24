package org.dlog.webapp.metrics.impl;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.LongUnaryOperator;
import java.util.stream.Stream;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.dlog.webapp.metrics.StoredLogsSizeSnapshot;
import org.dlog.webapp.utils.StorageSize;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Keeps the snapshot in an {@link AtomicReference}, so reads and the incremental updates need no
 * lock; only the walk that seeds the snapshot is {@code synchronized}.
 */
public class StoredLogsSizeCacheImpl implements StoredLogsSizeCache {
  private static final Logger log = LoggerFactory.getLogger(StoredLogsSizeCacheImpl.class);

  private final Path directory;
  private final LongSupplier clock;

  private final AtomicReference<StoredLogsSizeSnapshot> snapshotRef = new AtomicReference<>();

  public StoredLogsSizeCacheImpl(String basePath, LongSupplier clock) {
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
   *       total is maintained incrementally through {@link #addPersistedBytes(long)} and {@link
   *       #subtractFreedBytes(long)}.
   *   <li>On demand from {@link #get()} if the cache has not been seeded yet: either a read arrived
   *       before the scheduled seed ran, or {@link #reset()} cleared the snapshot.
   * </ul>
   *
   * <p>A scheduled task is used instead of an {@code ApplicationReadyEvent} listener so that the
   * recursive walk does not delay reporting the application as started. Any reader that comes
   * earlier just seeds the cache itself through {@link #get()}, and the {@code synchronized}
   * modifier guarantees the walk is not performed concurrently.
   */
  @Override
  @Scheduled(initialDelay = 0)
  public synchronized void refresh() {
    long sizeBytes;
    try {
      sizeBytes = calculateSize();
    } catch (Exception e) {
      StoredLogsSizeSnapshot previous = snapshotRef.get();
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
    snapshotRef.set(
        new StoredLogsSizeSnapshot.Builder()
            .sizeBytes(sizeBytes)
            .asOfMillis(clock.getAsLong())
            .build());
  }

  @Override
  public StoredLogsSizeSnapshot get() {
    StoredLogsSizeSnapshot ret = snapshotRef.get();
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

  @Override
  public void subtractFreedBytes(long bytes) {
    if (bytes <= 0) {
      return;
    }
    updateSize(sizeBytes -> sizeBytes - bytes);
  }

  /** Adds the size of a file that has just been closed. It is a no-op before the initial seed. */
  @Override
  public void addPersistedBytes(long bytes) {
    if (bytes <= 0) {
      return;
    }
    updateSize(sizeBytes -> sizeBytes + bytes);
  }

  /**
   * Replaces the snapshot with one whose size comes from applying the updater to the current size,
   * taken at the same moment. Does nothing before the initial seed.
   */
  private void updateSize(LongUnaryOperator sizeUpdater) {
    StoredLogsSizeSnapshot current;
    do {
      current = snapshotRef.get();
      if (current == null) {
        return;
      }
      StoredLogsSizeSnapshot updated =
          withSizeBytes(current, sizeUpdater.applyAsLong(current.getSizeBytes()));
      if (snapshotRef.compareAndSet(current, updated)) {
        return;
      }
    } while (true);
  }

  /**
   * Returns a copy of the snapshot that reports the given size instead, but taken at the same
   * moment.
   */
  private static StoredLogsSizeSnapshot withSizeBytes(
      StoredLogsSizeSnapshot snapshot, long sizeBytes) {
    return new StoredLogsSizeSnapshot.Builder()
        .sizeBytes(Math.max(0, sizeBytes))
        .asOfMillis(snapshot.getAsOfMillis())
        .build();
  }

  @Override
  public void reset() {
    snapshotRef.set(null);
  }

  /**
   * Recursively sums the sizes of the regular files in the logs directory, the same size that is
   * reported for a file when its stream closes. Missing directory is reported as zero-size. It is
   * visible for tests.
   */
  protected long calculateSize() {
    if (!Files.isDirectory(directory)) {
      return 0;
    }
    try (Stream<Path> files = Files.walk(directory)) {
      return files.filter(Files::isRegularFile).mapToLong(StorageSize::sizeBytes).sum();
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to walk stored logs directory " + directory, e);
    }
  }
}
