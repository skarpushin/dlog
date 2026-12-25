package org.dlog.webapp.logs_persister;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import org.dlog.webapp.logs_persister.impl.OwnCodePackagesImpl;

/**
 * Represents the base packages of the services' own code, as configured by the user, plus their
 * cache used on the exception persistence hot path.
 *
 * <p>The set is read from DB at most once per {@link #REFRESH_INTERVAL} and right after every
 * change made through this interface, so a change applies to the stack traces filtered down to the
 * own code frames immediately on this node and within one interval on the other nodes. If a load
 * fails, the previously loaded set stays in use: switching to "no packages" would silently leave
 * the exceptions registered from then on without a filtered stack trace example, and an empty set
 * is what there is to fall back to when the very first load fails.
 */
public interface OwnCodePackages {
  /** Holds how long the loaded set is used before it is re-read from DB. */
  Duration REFRESH_INTERVAL = Duration.ofMinutes(1);

  /**
   * Returns the cached base packages. The list is empty when none are configured and is never
   * {@code null}. A failing load never reaches the caller: this method sits on the path of every
   * persisted exception, so a storage which cannot be read at the moment must not fail the
   * persistence.
   */
  List<String> getBasePackages();

  /**
   * Re-reads the set from DB. Callers invoke it after changing the set through other means than
   * {@link #replace}.
   */
  void refresh();

  /**
   * Replaces the stored set with the given base packages and reloads the cache.
   *
   * @param basePackages distinct {@linkplain BasePackages#normalize(String) normalized} base
   *     packages
   * @throws org.summerb.validation.ValidationException when a new base package is not a valid
   *     package prefix, see {@link org.dlog.webapp.db.validation.OwnCodePackageRowValidation};
   *     nothing is changed then
   * @throws IllegalStateException when this instance is not backed by storage, see {@link #none()}
   */
  void replace(Collection<String> basePackages);

  /**
   * Creates an instance that always reports no packages, for callers that do not wire the setting
   * to storage (no stack trace is then ever filtered down to own code frames).
   */
  static OwnCodePackages none() {
    return new OwnCodePackagesImpl(null, System::currentTimeMillis, REFRESH_INTERVAL);
  }
}
