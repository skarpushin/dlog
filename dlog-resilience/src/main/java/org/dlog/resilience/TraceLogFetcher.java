package org.dlog.resilience;

import java.io.IOException;
import java.util.function.Consumer;

/**
 * Provides the trace events of the verification run by logging into the DLog Web UI and streaming
 * the messages of individual traces.
 *
 * <p>The production implementation is {@link DLogWebUiClient}; tests substitute stubs.
 * Implementations must be safe for concurrent use by several worker threads sharing one session.
 */
public interface TraceLogFetcher {

  /**
   * Logs into the DLog Web UI, establishing the session used by {@link #fetchTraceEvents}.
   *
   * @throws org.dlog.resilience.DLogAuthenticationException when the server rejects the credentials
   * @throws IOException on any other communication problem
   * @throws InterruptedException when the thread is interrupted while waiting for the server
   */
  void login() throws IOException, InterruptedException;

  /**
   * Fetches all events of one trace and feeds their messages to {@code messageConsumer} in the
   * order the server returns them. The implementation never throws; it reports the outcome via the
   * returned result.
   */
  TraceFetchResult fetchTraceEvents(String traceId, Consumer<String> messageConsumer);
}
