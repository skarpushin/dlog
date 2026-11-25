package org.dlog.client.appender.api;

/**
 * Not all senders can cheaply test if connection is available. This interface should be implemented
 * only by those who can test this quick and cheap
 */
public interface LogEventSenderConnectionStatus {

  /**
   * @return true if destination is available and can receive log records
   */
  boolean isCanSend();

  /**
   * Reports how many additional events the sender can accept right now without triggering its
   * rejection guards.
   *
   * <p>Callers may use this estimate to size submissions so that capacity-bound senders keep their
   * rejection paths cold. Senders that cannot cheaply bound their capacity report {@link
   * Integer#MAX_VALUE}; {@link #isCanSend()} and the sender's own submission guards remain the
   * authoritative safety net for raced or legacy callers. A value of {@code 0} or less means no
   * capacity at the moment: callers should keep their events pending and wait for readiness, and
   * {@link #setSenderReadyCallback} notifications can wake that wait early.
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
   * default implementation ignores the callback for senders without readiness notifications.
   *
   * @param callback action to run when the sender becomes ready, or {@code null} to clear
   */
  default void setSenderReadyCallback(Runnable callback) {}
}
