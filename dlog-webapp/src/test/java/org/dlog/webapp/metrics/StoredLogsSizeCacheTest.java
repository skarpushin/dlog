package org.dlog.webapp.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.dlog.webapp.metrics.impl.StoredLogsSizeCacheImpl;
import org.dlog.webapp.utils.StorageSize;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.scheduling.annotation.Scheduled;

public class StoredLogsSizeCacheTest {

  private static final long T0 = 1_700_000_000_000L;

  @TempDir Path tempDir;

  @Test
  public void testGetCalculatesSizeRecursivelyIncludingNestedSubdirs() throws IOException {
    // Given: files in the root and a nested subdir, as in the sharded storage layout
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir.resolve("nested"));
    write(logsDir.resolve("a.txt"), 3);
    write(logsDir.resolve("b.txt"), 5);
    write(logsDir.resolve("nested").resolve("c.txt"), 2);

    StoredLogsSizeCache cache = new StoredLogsSizeCacheImpl(logsDir.toString(), () -> T0);

    // When/Then
    StoredLogsSizeSnapshot ret = cache.get();
    assertEquals(
        StorageSize.sizeBytes(logsDir.resolve("a.txt"))
            + StorageSize.sizeBytes(logsDir.resolve("b.txt"))
            + StorageSize.sizeBytes(logsDir.resolve("nested").resolve("c.txt")),
        ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
  }

  @Test
  public void testMissingDirectoryIsReportedAsZeroWithFreshTimestamp() {
    // Given: path pointing to a non-existing directory
    StoredLogsSizeCache cache =
        new StoredLogsSizeCacheImpl(tempDir.resolve("nonexistent").toString(), () -> T0);

    // When/Then
    StoredLogsSizeSnapshot ret = cache.get();
    assertEquals(0, ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
  }

  @Test
  public void testLazyGetCalculatesSizeWhenNeverRefreshed() throws IOException {
    // Given: 4 bytes on disk, no refresh() call yet
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir);
    write(logsDir.resolve("a.txt"), 4);
    StoredLogsSizeCache cache = new StoredLogsSizeCacheImpl(logsDir.toString(), () -> T0);

    // When/Then: first get() calculates the size on the spot instead of returning nothing
    StoredLogsSizeSnapshot ret = cache.get();
    assertEquals(StorageSize.sizeBytes(logsDir.resolve("a.txt")), ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
  }

  @Test
  public void testGetServesCachedSnapshotWithoutRecalculatingOnEveryRequest() throws IOException {
    // Given: cache which counts underlying calculations, refreshed once at T0
    AtomicInteger calculations = new AtomicInteger();
    StoredLogsSizeCache cache =
        new StoredLogsSizeCacheImpl(tempDir.toString(), () -> T0) {
          @Override
          protected long calculateSize() {
            calculations.incrementAndGet();
            return super.calculateSize();
          }
        };
    Path firstFile = tempDir.resolve("a.txt");
    write(firstFile, 10);
    cache.refresh();

    // When: files change on disk, but several requests hit get()
    write(tempDir.resolve("b.txt"), 100);
    cache.get();
    cache.get();

    // Then: cached snapshot is served, no re-walk happened per request
    StoredLogsSizeSnapshot ret = cache.get();
    assertEquals(StorageSize.sizeBytes(firstFile), ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
    assertEquals(1, calculations.get());
  }

  @Test
  public void testAddBytesUpdatesSeededSnapshotWithoutChangingTimestamp() throws IOException {
    // Given: one file seeded at T0
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir);
    Path firstFile = logsDir.resolve("a.txt");
    write(firstFile, 10);
    StoredLogsSizeCache cache = new StoredLogsSizeCacheImpl(logsDir.toString(), () -> T0);
    cache.refresh();

    // When: a newly closed file reports its size
    Path secondFile = logsDir.resolve("b.txt");
    write(secondFile, 100);
    cache.addPersistedBytes(StorageSize.sizeBytes(secondFile));

    // Then: the seeded value is adjusted without changing its timestamp
    StoredLogsSizeSnapshot ret = cache.get();
    assertEquals(
        StorageSize.sizeBytes(firstFile) + StorageSize.sizeBytes(secondFile), ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
    cache.addPersistedBytes(0);
    cache.addPersistedBytes(-1);
    assertEquals(ret.getSizeBytes(), cache.get().getSizeBytes());
  }

  @Test
  public void testFailedRefreshKeepsPreviousSnapshot() throws IOException {
    // Given: cache with a working size snapshot
    AtomicLong nowMillis = new AtomicLong(T0);
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir);
    Path file = logsDir.resolve("a.txt");
    write(file, 10);
    AtomicBoolean failNext = new AtomicBoolean(false);
    StoredLogsSizeCache cache =
        new StoredLogsSizeCacheImpl(logsDir.toString(), nowMillis::get) {
          @Override
          protected long calculateSize() {
            if (failNext.get()) {
              throw new IllegalStateException("simulated IO failure");
            }
            return super.calculateSize();
          }
        };
    cache.refresh();

    // When: refresh fails
    failNext.set(true);
    nowMillis.set(T0 + 5 * 60 * 1000L);
    cache.refresh();

    // Then: previous good snapshot is kept instead of being replaced by a zero
    StoredLogsSizeSnapshot ret = cache.get();
    assertEquals(StorageSize.sizeBytes(file), ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
  }

  @Test
  public void testFailedFirstRefreshReportsZeroSize() throws IOException {
    // Given: a cache whose first calculation fails
    StoredLogsSizeCache cache =
        new StoredLogsSizeCacheImpl(tempDir.toString(), () -> T0) {
          @Override
          protected long calculateSize() {
            throw new IllegalStateException("simulated IO failure");
          }
        };

    // When: a read arrives before any successful calculation
    StoredLogsSizeSnapshot ret = cache.get();

    // Then: the size is reported as zero instead of the read failing
    assertEquals(0, ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
  }

  @Test
  public void testSubtractFreedBytesAdjustsSnapshotWithoutRecalculation() throws IOException {
    // Given: one file on disk, snapshot taken at T0
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir);
    Path file = logsDir.resolve("a.txt");
    write(file, 10);
    StoredLogsSizeCache cache = new StoredLogsSizeCacheImpl(logsDir.toString(), () -> T0);
    cache.refresh();
    long fileBytes = StorageSize.sizeBytes(file);

    // When: a consumer deletes the file and reports the bytes it freed
    Files.delete(file);
    cache.subtractFreedBytes(fileBytes);

    // Then: the snapshot reflects the freed bytes without a directory re-walk
    // and keeps the "as of" moment of the underlying measurement
    StoredLogsSizeSnapshot ret = cache.get();
    assertEquals(0, ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
  }

  @Test
  public void testSubtractFreedBytesDoesNotGoBelowZero() throws IOException {
    // Given: snapshot of the size of one file
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir);
    Path file = logsDir.resolve("a.txt");
    write(file, 10);
    StoredLogsSizeCache cache = new StoredLogsSizeCacheImpl(logsDir.toString(), () -> T0);
    cache.refresh();

    // When: more bytes are reported freed than the snapshot holds
    cache.subtractFreedBytes(100);

    // Then: the reported size floors at zero instead of going negative
    assertEquals(0, cache.get().getSizeBytes());
  }

  @Test
  public void testSubtractFreedBytesIsNoOpBeforeFirstCalculationAndForNonPositiveValues()
      throws IOException {
    // Given: 4 bytes on disk, size never calculated yet
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir);
    write(logsDir.resolve("a.txt"), 4);
    StoredLogsSizeCache cache = new StoredLogsSizeCacheImpl(logsDir.toString(), () -> T0);

    // When: freed bytes are reported before any get()/refresh() call
    cache.subtractFreedBytes(2);

    // Then: there was nothing cached to adjust, so the first get() reports the real size
    assertEquals(StorageSize.sizeBytes(logsDir.resolve("a.txt")), cache.get().getSizeBytes());

    // ...and non-positive values are ignored
    cache.subtractFreedBytes(0);
    cache.subtractFreedBytes(-5);
    assertEquals(StorageSize.sizeBytes(logsDir.resolve("a.txt")), cache.get().getSizeBytes());
  }

  @Test
  public void testResetReSeedsOnNextRead() throws IOException {
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir);
    Path file = logsDir.resolve("a.txt");
    write(file, 10);
    AtomicLong nowMillis = new AtomicLong(T0);
    StoredLogsSizeCache cache = new StoredLogsSizeCacheImpl(logsDir.toString(), nowMillis::get);
    cache.refresh();

    Files.delete(file);
    cache.reset();
    nowMillis.set(T0 + 1);

    assertEquals(0, cache.get().getSizeBytes());
    assertEquals(T0 + 1, cache.get().getAsOfMillis());
  }

  @Test
  public void testScheduledSeedRunsOnceFromStartup() throws Exception {
    // When/Then: the initial seed has no recurring rate or delay
    Scheduled annotation =
        StoredLogsSizeCacheImpl.class.getMethod("refresh").getAnnotation(Scheduled.class);
    assertEquals(-1, annotation.fixedRate());
    assertEquals(-1, annotation.fixedDelay());
    assertEquals(0, annotation.initialDelay());
  }

  private static void write(Path file, int sizeBytes) throws IOException {
    Files.write(file, new byte[sizeBytes]);
  }
}
