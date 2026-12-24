package org.dlog.webapp.logs_persister.impl;

import com.google.common.base.Preconditions;
import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.db.rows.OwnCodePackageRow;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

/**
 * Loads the base packages from the {@code own_code_packages} table and keeps them in one state
 * object that a reload replaces as a whole, so a reader that finds a fresh set never waits for the
 * lock.
 */
public class OwnCodePackagesImpl implements OwnCodePackages {
  private static final Logger log = LoggerFactory.getLogger(OwnCodePackagesImpl.class);

  /**
   * Is {@code null} when this instance is not backed by storage, see {@link
   * OwnCodePackages#none()}.
   */
  private final OwnCodePackageRowService rowService;

  private final LongSupplier clock;
  private final long refreshIntervalMs;
  private final Object lock = new Object();

  /**
   * Holds the loaded set and the moment of the last load, successful or not. A reload replaces the
   * whole state, so a reader which finds a fresh set never waits for the lock.
   */
  private record State(List<String> basePackages, long loadedAt) {}

  /** Is {@code null} until the first load. */
  private volatile State state;

  public OwnCodePackagesImpl(
      OwnCodePackageRowService rowService, LongSupplier clock, Duration refreshInterval) {
    this.rowService = rowService;
    this.clock = clock;
    this.refreshIntervalMs = refreshInterval.toMillis();
  }

  @Override
  public List<String> getBasePackages() {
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

  @Override
  public void refresh() {
    synchronized (lock) {
      reload();
    }
  }

  @Override
  @Transactional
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
    State reloaded;
    try {
      reloaded = new State(loadFromDb(), now);
    } catch (RuntimeException e) {
      // Keep the set loaded before (see the OwnCodePackages javadoc). The next attempt is deferred
      // by
      // one interval so that a failing DB does not add a query to every persisted exception
      log.warn("Failed to load own code packages, keeping the previously loaded set", e);
      reloaded = new State(state == null ? List.of() : state.basePackages(), now);
    }
    state = reloaded;
  }

  private List<String> loadFromDb() {
    if (rowService == null) {
      return List.of();
    }
    return rowService.findAll().stream().map(OwnCodePackageRow::getBasePackage).sorted().toList();
  }
}
