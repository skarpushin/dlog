package org.dlog.webapp.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.scheduling.annotation.Scheduled;

public class StoredLogsSizeCacheTest {

  private static final long T0 = 1_700_000_000_000L;

  @TempDir Path tempDir;

  @Test
  public void testGetCalculatesSizeRecursivelyIncludingNestedSubdirs() throws IOException {
    // Given: 3 + 5 bytes in the root and 2 bytes in a nested subdir
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir.resolve("nested"));
    write(logsDir.resolve("a.txt"), 3);
    write(logsDir.resolve("b.txt"), 5);
    write(logsDir.resolve("nested").resolve("c.txt"), 2);

    StoredLogsSizeCache cache = new StoredLogsSizeCache(logsDir.toString(), () -> T0);

    // When/Then
    StoredLogsSizeCache.Snapshot ret = cache.get();
    assertEquals(10, ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
  }

  @Test
  public void testMissingDirectoryIsReportedAsZeroWithFreshTimestamp() {
    // Given: path pointing to a non-existing directory
    StoredLogsSizeCache cache =
        new StoredLogsSizeCache(tempDir.resolve("nonexistent").toString(), () -> T0);

    // When/Then
    StoredLogsSizeCache.Snapshot ret = cache.get();
    assertEquals(0, ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
  }

  @Test
  public void testLazyGetCalculatesSizeWhenNeverRefreshed() throws IOException {
    // Given: 4 bytes on disk, no refresh() call yet
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir);
    write(logsDir.resolve("a.txt"), 4);
    StoredLogsSizeCache cache = new StoredLogsSizeCache(logsDir.toString(), () -> T0);

    // When/Then: first get() calculates the size on the spot instead of returning nothing
    StoredLogsSizeCache.Snapshot ret = cache.get();
    assertEquals(4, ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
  }

  @Test
  public void testGetServesCachedSnapshotWithoutRecalculatingOnEveryRequest() throws IOException {
    // Given: cache which counts underlying calculations, refreshed once at T0
    AtomicInteger calculations = new AtomicInteger();
    StoredLogsSizeCache cache =
        new StoredLogsSizeCache(tempDir.toString(), () -> T0) {
          @Override
          protected long calculateSize() {
            calculations.incrementAndGet();
            return super.calculateSize();
          }
        };
    write(tempDir.resolve("a.txt"), 10);
    cache.refresh();

    // When: files change on disk, but several requests hit get()
    write(tempDir.resolve("b.txt"), 100);
    cache.get();
    cache.get();

    // Then: cached snapshot is served, no re-walk happened per request
    StoredLogsSizeCache.Snapshot ret = cache.get();
    assertEquals(10, ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
    assertEquals(1, calculations.get());
  }

  @Test
  public void testRefreshRecalculatesSizeAndTimestamp() throws IOException {
    // Given: 10 bytes on disk at T0
    AtomicLong nowMillis = new AtomicLong(T0);
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir);
    write(logsDir.resolve("a.txt"), 10);
    StoredLogsSizeCache cache = new StoredLogsSizeCache(logsDir.toString(), nowMillis::get);
    cache.refresh();

    // When: another 100 bytes appear and the background refresh runs 5 minutes later
    write(logsDir.resolve("b.txt"), 100);
    long fiveMinutesLater = T0 + 5 * 60 * 1000L;
    nowMillis.set(fiveMinutesLater);
    cache.refresh();

    // Then: new size is picked up and timestamp is moved to the refresh moment
    StoredLogsSizeCache.Snapshot ret = cache.get();
    assertEquals(110, ret.getSizeBytes());
    assertEquals(fiveMinutesLater, ret.getAsOfMillis());
  }

  @Test
  public void testFailedRefreshKeepsPreviousSnapshot() throws IOException {
    // Given: cache with a working snapshot of 10 bytes
    AtomicLong nowMillis = new AtomicLong(T0);
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir);
    write(logsDir.resolve("a.txt"), 10);
    AtomicBoolean failNext = new AtomicBoolean(false);
    StoredLogsSizeCache cache =
        new StoredLogsSizeCache(logsDir.toString(), nowMillis::get) {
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
    StoredLogsSizeCache.Snapshot ret = cache.get();
    assertEquals(10, ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
  }

  @Test
  public void testSubtractFreedBytesAdjustsSnapshotWithoutRecalculation() throws IOException {
    // Given: 10 bytes on disk, snapshot taken at T0
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir);
    write(logsDir.resolve("a.txt"), 10);
    StoredLogsSizeCache cache = new StoredLogsSizeCache(logsDir.toString(), () -> T0);
    cache.refresh();

    // When: a consumer deletes the files and reports the bytes it freed
    Files.delete(logsDir.resolve("a.txt"));
    cache.subtractFreedBytes(7);

    // Then: the snapshot reflects the freed bytes without a directory re-walk
    // and keeps the "as of" moment of the underlying measurement
    StoredLogsSizeCache.Snapshot ret = cache.get();
    assertEquals(3, ret.getSizeBytes());
    assertEquals(T0, ret.getAsOfMillis());
  }

  @Test
  public void testSubtractFreedBytesDoesNotGoBelowZero() throws IOException {
    // Given: snapshot of 10 bytes
    Path logsDir = tempDir.resolve("log-data");
    Files.createDirectories(logsDir);
    write(logsDir.resolve("a.txt"), 10);
    StoredLogsSizeCache cache = new StoredLogsSizeCache(logsDir.toString(), () -> T0);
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
    StoredLogsSizeCache cache = new StoredLogsSizeCache(logsDir.toString(), () -> T0);

    // When: freed bytes are reported before any get()/refresh() call
    cache.subtractFreedBytes(2);

    // Then: there was nothing cached to adjust, so the first get() reports the real size
    assertEquals(4, cache.get().getSizeBytes());

    // ...and non-positive values are ignored
    cache.subtractFreedBytes(0);
    cache.subtractFreedBytes(-5);
    assertEquals(4, cache.get().getSizeBytes());
  }

  @Test
  public void testScheduledRefreshAnnotationRunsEveryFiveMinutesFromStartup() throws Exception {
    // When/Then: fixedRate of 5 minutes with no initial delay
    Scheduled annotation =
        StoredLogsSizeCache.class.getMethod("refresh").getAnnotation(Scheduled.class);
    assertEquals(StoredLogsSizeCache.REFRESH_RATE_MINUTES, annotation.fixedRate());
    assertEquals(0, annotation.initialDelay());
    assertTrue(annotation.timeUnit() == java.util.concurrent.TimeUnit.MINUTES);
  }

  private static void write(Path file, int sizeBytes) throws IOException {
    Files.write(file, new byte[sizeBytes]);
  }
}
