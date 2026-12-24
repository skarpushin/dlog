package org.dlog.client.code.api;

/**
 * Defines how service-boundary code discovers the name of the action that a request represents.
 *
 * @param <T> type of request
 */
public interface DLogActionDiscover<T> {
  /**
   * Discovers the name of the action that the given request represents, for inclusion in log
   * events.
   *
   * @param source request whose action name is discovered
   */
  String discover(T source);
}
