package org.dlog.webapp.utils;

import com.google.common.base.Preconditions;
import java.time.Duration;

public class PostponedRun {

  private final Runnable runnable;
  private final Object syncRoot;
  private final long poolingPeriodMs;
  private final long millisToAdd;

  private volatile long expiresAt = 0;
  private long processedAt = 0;

  private final Thread thread;

  /**
   * @param runnable the runnable to run
   * @param syncRoot sync root for synchronizing on before running runnable
   * @param poolingPeriod how often to check if it is time to run runnable
   */
  public PostponedRun(
      Runnable runnable, Object syncRoot, Duration duration, Duration poolingPeriod) {
    Preconditions.checkNotNull(duration, "duration required");
    Preconditions.checkNotNull(runnable, "Runnable required");
    Preconditions.checkNotNull(syncRoot, "syncRoot required");
    Preconditions.checkNotNull(poolingPeriod, "poolingPeriod required");

    this.millisToAdd = duration.toMillis();
    this.runnable = runnable;
    this.syncRoot = syncRoot;
    this.poolingPeriodMs = poolingPeriod.toMillis();
    thread = new Thread(checker);
    thread.setDaemon(true);
    thread.start();
  }

  /** Postpone runnable invocation for provided amount of milliseconds */
  public void postpone() {
    expiresAt = System.currentTimeMillis() + millisToAdd;
  }

  @SuppressWarnings("FieldCanBeLocal")
  private final Runnable checker =
      new Runnable() {
        @Override
        public void run() {
          while (true) {
            if (isItTimeToRunRunnable()) {
              synchronized (syncRoot) {
                if (isItTimeToRunRunnable()) {
                  processedAt = expiresAt;
                  runnable.run();
                }
              }
            }

            try {
              //noinspection BusyWait
              Thread.sleep(poolingPeriodMs);
            } catch (InterruptedException e) {
              return;
            }
          }
        }

        private boolean isItTimeToRunRunnable() {
          // Strictly greater: paired PostponedCall.isExpired() also requires now > expiresAt, so a
          // wake landing exactly on expiresAt must not consume the trigger (processedAt =
          // expiresAt) without running the runnable - otherwise it would never run.
          return expiresAt != processedAt && System.currentTimeMillis() > expiresAt;
        }
      };
}
