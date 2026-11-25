package org.dlog.webapp.inbound.via_own_server.handlers;

import org.dlog.shared.dto.LogEventData;

/**
 * Dispatches decoded log events to the persistence layer.
 *
 * <p>Implementations decide how events reach {@code LogsPersistService} - a trivial implementation
 * hands each event to an executor, while the production one groups events by trace-id shard and
 * persists them in batches. The callback must be executed exactly once per event, whether or not
 * persistence succeeded, because the caller uses it to release its in-flight permit.
 */
public interface PersistDispatcher {

  /**
   * Dispatches one event for persistence.
   *
   * @param event event to persist
   * @param onComplete callback to invoke when the event no longer occupies in-flight capacity
   */
  void dispatch(LogEventData event, Runnable onComplete);

  /** Stops the dispatcher; queued events are completed without being persisted. */
  void shutdown();
}
