package org.dlog.resilience;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Holds the shared state of one generation run, which consists of the deadline, the trace quota,
 * the graceful stop flag and the errors.
 *
 * <p>Workers atomically claim traces from the quota so the run produces exactly the requested
 * number of traces regardless of thread count.
 */
public class GenerationControl {
  private final long deadlineMillis;
  private final int tracesQuota;
  private final AtomicInteger claimedTraces = new AtomicInteger();
  private final AtomicLong completedTraces = new AtomicLong();
  private final AtomicBoolean stopRequested = new AtomicBoolean();
  private final AtomicBoolean failed = new AtomicBoolean();
  private final List<String> errors = new ArrayList<>();

  /**
   * Constructs the control with the given deadline and trace quota.
   *
   * @param deadlineMillis epoch millis after which no more traces are claimed; 0 means unbounded
   * @param tracesQuota total traces the run should produce; 0 means unbounded
   */
  public GenerationControl(long deadlineMillis, int tracesQuota) {
    this.deadlineMillis = deadlineMillis;
    this.tracesQuota = tracesQuota;
  }

  public boolean isStopRequested() {
    return stopRequested.get();
  }

  /** Requests a graceful stop; workers finish the trace they are currently generating. */
  public void requestStop() {
    stopRequested.set(true);
  }

  public long getCompletedTraces() {
    return completedTraces.get();
  }

  public boolean isFailed() {
    return failed.get();
  }

  public synchronized List<String> getErrors() {
    return new ArrayList<>(errors);
  }

  /** Marks the run as failed, records the error and stops claiming new traces. */
  public synchronized void markFailed(String message) {
    failed.set(true);
    errors.add(message);
    requestStop();
  }

  /** Atomically claims permission to generate one more trace, or reports the run is over. */
  public boolean tryClaimTrace() {
    if (stopRequested.get()) {
      return false;
    }
    if (deadlineMillis > 0 && System.currentTimeMillis() >= deadlineMillis) {
      return false;
    }
    if (tracesQuota > 0) {
      int claimed = claimedTraces.incrementAndGet();
      if (claimed > tracesQuota) {
        claimedTraces.decrementAndGet();
        return false;
      }
    }
    return true;
  }

  /** A worker calls this method after it records one fully generated trace. */
  public void traceCompleted() {
    completedTraces.incrementAndGet();
  }
}
