package org.dlog.client.appender.api;

/**
 * Determines cheaply whether a log sender's destination is currently able to receive log records.
 */
public interface LogEventSenderConnectionStatus {

  /**
   * Reports whether the destination is available and can receive log records.
   *
   * @return {@code true} when the destination is available and can receive log records
   */
  boolean isCanSend();

  /**
   * Reports how many additional events the sender can accept right now without triggering its
   * rejection guards.
   *
   * <p>Callers may use this estimate to size submissions so that capacity-bound senders keep their
   * rejection paths cold. The default implementation returns {@link Integer#MAX_VALUE}, which says
   * that the capacity of the sender is not bounded; it is kept for backwards-compatibility, so that
   * a sender implemented before this method existed does not have to be recompiled. {@link
   * #isCanSend()} and the sender's own submission guards remain the authoritative safety net for
   * raced or legacy callers. A value of {@code 0} or less means that no capacity is available at
   * the moment. Callers then keep their events pending, and {@link #setSenderReadyCallback}
   * notifications can wake that wait early.
   *
   * @return how many more events the sender can currently accept without a rejection
   */
  default int getAvailableWriteSlots() {
    return Integer.MAX_VALUE;
  }

  /**
   * Registers a callback invoked by the sender when it becomes ready to accept events again.
   *
   * <p>Senders that can detect readiness transitions (channel writability, authentication
   * confirmation, write completions) call the callback instead of forcing callers to poll on a
   * fixed timer. The callback may be invoked from arbitrary sender threads, must be cheap, and must
   * not submit log events. Passing {@code null} clears any previously registered callback. The
   * default implementation accepts the callback and never invokes it; it is kept for
   * backwards-compatibility, so that a sender implemented before this method existed does not have
   * to be recompiled.
   *
   * @param callback action to run when the sender becomes ready, or {@code null} to clear
   */
  default void setSenderReadyCallback(Runnable callback) {}
}
