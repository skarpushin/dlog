package org.dlog.webapp.logs_persister;

import com.google.common.base.Preconditions;
import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.db.rows.OwnCodePackageRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Base packages of the services' own code, as configured by the user, plus the cache of them used
 * on the exception persistence hot path.
 *
 * <p>The set is read from DB at most once per {@link #REFRESH_INTERVAL} and right after every
 * change made through this class, so a change applies to the exception hash calculation immediately
 * on this node and within one interval on the other nodes. If a refresh fails, the previously
 * loaded set stays in use: switching to "no packages" would silently change how exception hashes
 * are calculated.
 */
public class OwnCodePackages {
  /** How long the loaded set is used before it is re-read from DB. */
  public static final Duration REFRESH_INTERVAL = Duration.ofMinutes(1);

  /** Matches the DB column length: the stored value includes the terminating dot. */
  private static final int MAX_BASE_PACKAGE_LENGTH = 255;

  private static final Pattern BASE_PACKAGE_PATTERN =
      Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*");

  private static final Logger log = LoggerFactory.getLogger(OwnCodePackages.class);

  /** Null when this instance is not backed by storage, see {@link #none()}. */
  private final OwnCodePackageRowService rowService;

  private final LongSupplier clock;
  private final long refreshIntervalMs;
  private final Object lock = new Object();

  /** The loaded set and when it was loaded last, successfully or not. Null until the first load. */
  private record State(List<String> basePackages, long loadedAt) {}

  private volatile State state;

  public OwnCodePackages(
      OwnCodePackageRowService rowService, LongSupplier clock, Duration refreshInterval) {
    this.rowService = rowService;
    this.clock = clock;
    this.refreshIntervalMs = refreshInterval.toMillis();
  }

  /**
   * @return an instance that always reports no packages, for callers that do not wire the setting
   *     to storage (exception hashes are then always calculated the line-less way)
   */
  public static OwnCodePackages none() {
    return new OwnCodePackages(null, System::currentTimeMillis, REFRESH_INTERVAL);
  }

  /**
   * @return the cached base packages, empty when none are configured; never {@code null}
   */
  public List<String> get() {
    State current = state;
    if (current != null && clock.getAsLong() - current.loadedAt() < refreshIntervalMs) {
      return current.basePackages();
    }
    synchronized (lock) {
      if (state == null || clock.getAsLong() - state.loadedAt() >= refreshIntervalMs) {
        reload();
      }
      return state.basePackages();
    }
  }

  /** Re-reads the set from DB. Call after changing it through other means than {@link #replace}. */
  public void refresh() {
    synchronized (lock) {
      reload();
    }
  }

  /**
   * Replaces the stored set with the given base packages and reloads the cache.
   *
   * @param basePackages distinct {@linkplain #normalizeBasePackage(String) normalized} base
   *     packages
   */
  public void replace(Collection<String> basePackages) {
    Preconditions.checkState(rowService != null, "Own code packages are not backed by storage");
    synchronized (lock) {
      Set<String> existing = new HashSet<>();
      for (OwnCodePackageRow row : rowService.findAll()) {
        if (basePackages.contains(row.getBasePackage())) {
          existing.add(row.getBasePackage());
        } else {
          rowService.deleteById(row.getId());
        }
      }
      for (String basePackage : basePackages) {
        if (!existing.contains(basePackage)) {
          OwnCodePackageRow row = new OwnCodePackageRow();
          row.setBasePackage(basePackage);
          rowService.create(row);
        }
      }
      reload();
    }
  }

  private void reload() {
    long now = clock.getAsLong();
    try {
      state = new State(loadFromDb(), now);
    } catch (RuntimeException e) {
      // Keep the set loaded before. The next attempt is deferred by one interval so that a failing
      // DB does not add a query to every persisted exception
      log.warn("Failed to load own code packages, keeping the previously loaded set", e);
      state = new State(state == null ? List.of() : state.basePackages(), now);
    }
  }

  private List<String> loadFromDb() {
    if (rowService == null) {
      return List.of();
    }
    return rowService.findAll().stream().map(OwnCodePackageRow::getBasePackage).sorted().toList();
  }

  /**
   * Parses base packages entered as free text, one per line; surrounding whitespace and empty lines
   * are ignored.
   *
   * @return distinct {@linkplain #normalizeBasePackage(String) normalized} base packages, in the
   *     order of entry
   * @throws IllegalArgumentException naming the first entry that is not a valid package
   */
  public static List<String> parseBasePackages(String text) {
    if (text == null) {
      return List.of();
    }
    Set<String> ret = new LinkedHashSet<>();
    for (String line : text.split("\\R")) {
      if (!line.trim().isEmpty()) {
        ret.add(normalizeBasePackage(line));
      }
    }
    return List.copyOf(ret);
  }

  /**
   * @param basePackage package as entered, with or without the terminating dot
   * @return the package prefix terminated with a dot, e.g. {@code "com.example."}
   * @throws IllegalArgumentException if it is not a valid Java package name
   */
  public static String normalizeBasePackage(String basePackage) {
    String ret = basePackage.trim();
    if (ret.endsWith(".")) {
      ret = ret.substring(0, ret.length() - 1);
    }
    if (ret.isEmpty()
        || ret.length() + 1 > MAX_BASE_PACKAGE_LENGTH
        || !BASE_PACKAGE_PATTERN.matcher(ret).matches()) {
      throw new IllegalArgumentException("Not a valid package: '" + basePackage.trim() + "'");
    }
    return ret + ".";
  }
}
