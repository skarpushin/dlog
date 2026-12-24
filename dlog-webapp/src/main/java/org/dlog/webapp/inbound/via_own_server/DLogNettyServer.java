package org.dlog.webapp.inbound.via_own_server;

/**
 * Receives log events from DLog clients over the own TCP port of the server. The port is bound when
 * the server starts and is released when it stops.
 */
public interface DLogNettyServer {

  /**
   * Binds the server socket on the configured port and starts accepting connections.
   *
   * @throws RuntimeException when the port cannot be bound
   */
  void start();

  /**
   * Stops accepting connections, closes the server socket and waits until the already accepted
   * connections are finished with.
   */
  void stop() throws InterruptedException;

  /** Blocks the calling thread until the server socket is closed. */
  void blockThreadUntilServerStopped() throws InterruptedException;
}
