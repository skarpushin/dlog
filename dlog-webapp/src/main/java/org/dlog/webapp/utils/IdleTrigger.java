package org.dlog.webapp.utils;

import com.google.common.base.Preconditions;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a task after no new {@link #postpone()} call arrives during the configured quiet period. A
 * daemon thread checks for due tasks and runs them while holding the supplied lock.
 *
 * <p>It serves to trigger deferred work during idle periods, for example by passing {@link
 * KeyedDebouncingCaller#flushExpired()} as the task. The supplied lock must be the same one the
 * code accessing that work uses; failed runs are retried on a later polling cycle.
 */
public class IdleTrigger {
  private static final Logger log = LoggerFactory.getLogger(IdleTrigger.class);

  private final Runnable runnable;
  private final Object syncRoot;
  private final long pollingPeriodMs;
  private final long millisToAdd;

  private volatile long expiresAt = 0;
  private long processedAt = 0;

  private final Thread thread;

  /**
   * Creates a daemon checker for a task that runs after the quiet period.
   *
   * @param threadName name of the checker thread
   * @param runnable task to run
   * @param syncRoot lock to hold while running the task
   * @param duration quiet period after the most recent {@link #postpone()} call
   * @param pollingPeriod interval between checks for a due task
   */
  public IdleTrigger(
      String threadName,
      Runnable runnable,
      Object syncRoot,
      Duration duration,
      Duration pollingPeriod) {
    Preconditions.checkNotNull(threadName, "threadName required");
    Preconditions.checkNotNull(duration, "duration required");
    Preconditions.checkNotNull(runnable, "Runnable required");
    Preconditions.checkNotNull(syncRoot, "syncRoot required");
    Preconditions.checkNotNull(pollingPeriod, "pollingPeriod required");

    this.millisToAdd = duration.toMillis();
    this.runnable = runnable;
    this.syncRoot = syncRoot;
    this.pollingPeriodMs = pollingPeriod.toMillis();
    thread = new Thread(checker, threadName);
    thread.setDaemon(true);
    thread.start();
  }

  /** Resets the quiet period, postponing the next task run until it elapses. */
  public void postpone() {
    expiresAt = System.currentTimeMillis() + millisToAdd;
  }

  @SuppressWarnings("FieldCanBeLocal")
  private final Runnable checker =
      new Runnable() {
        @Override
        public void run() {
          while (true) {
            runIfDue();

            try {
              //noinspection BusyWait
              Thread.sleep(pollingPeriodMs);
            } catch (InterruptedException ignored) {
              // Nobody interrupts the checker thread, but a daemon thread must not keep the
              // application from exiting
              return;
            }
          }
        }
      };

  /** Runs the task under the lock when its quiet period has elapsed. */
  private void runIfDue() {
    if (!isItTimeToRunRunnable()) {
      return;
    }
    synchronized (syncRoot) {
      if (!isItTimeToRunRunnable()) {
        return;
      }
      try {
        runnable.run();
        // Mark as processed only after a successful run: a failed run leaves
        // processedAt stale so the failure is retried on the next polling wake,
        // instead of stranding the deferred work.
        processedAt = expiresAt;
      } catch (Exception e) {
        log.warn("Deferred run failed, will retry on next polling wake", e);
      }
    }
  }

  private boolean isItTimeToRunRunnable() {
    // Strictly greater: paired KeyedDebouncingCaller.isExpired() also requires now >
    // expiresAt, so a
    // wake landing exactly on expiresAt must not consume the trigger (processedAt =
    // expiresAt) without running the runnable - otherwise it would never run.
    return expiresAt != processedAt && System.currentTimeMillis() > expiresAt;
  }
}
