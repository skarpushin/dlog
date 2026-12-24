package org.dlog.webapp.metrics;

/**
 * Accumulates the count of log events per minute, maintaining a ring buffer of per-minute buckets.
 * It answers instantly how many events were received during the last N minutes (up to the capacity
 * of the buffer, e.g. 5 or 30 minutes).
 *
 * <p>It also answers instantly with the average events-per-second rate accounted during such a
 * window; the denominator is resolved from the earliest accounted event instead of the constant
 * whole-window size, so the rate is not underestimated when accounted events cover only part of the
 * window (e.g. when the application just started or traffic just resumed).
 *
 * <p>The counter is designed to be called from a single thread (the log events persisting thread),
 * but it is safe to use from multiple threads.
 */
public interface LogEventsRateCounter {
  /** Holds the default number of one-minute buckets kept in the buffer. */
  int DEFAULT_CAPACITY_MINUTES = 30;

  long MILLIS_PER_MINUTE = 60 * 1000L;

  /**
   * Registers the arrival of one log event at the given time.
   *
   * @param nowMillis epoch millis of the moment when event arrived
   */
  void recordEvent(long nowMillis);

  /**
   * Counts the events recorded during the given window ending at the current time.
   *
   * @param nowMillis epoch millis of the current time
   * @param windowMinutes size of the time window (in minutes) to count events for
   * @return count of events recorded during last windowMinutes one-minute buckets, including the
   *     current (possibly partial) one
   */
  long countInLastMinutes(long nowMillis, int windowMinutes);

  /** Counts the events recorded during the last 5 minutes. */
  long countInLast5Minutes();

  /** Counts the events recorded during the last 30 minutes. */
  long countInLast30Minutes();

  /**
   * Finds the start of the earliest one-minute bucket with accounted events within the window.
   *
   * @param nowMillis epoch millis of the current time
   * @param windowMinutes size of the time window (in minutes) to find the earliest event for
   * @return epoch millis of the start of the earliest one-minute bucket which has accounted events
   *     within the window, -1 when there are no accounted events in the window. The exact event
   *     time within the minute is not tracked; the start of its bucket is used instead
   */
  long findEarliestEventMillis(long nowMillis, int windowMinutes);

  /**
   * Calculates the average events-per-second rate accounted during the window.
   *
   * @param nowMillis epoch millis of the current time
   * @param windowMinutes size of the time window (in minutes) to calculate the rate for
   * @return average count of events per second accounted during the window. The denominator is the
   *     period actually covered by accounted events, from the start of the earliest one-minute
   *     bucket with events until nowMillis (but at least 1 second), not the constant whole-window
   *     size. Returns 0 when there are no accounted events in the window
   */
  double eventsPerSecondInLastMinutes(long nowMillis, int windowMinutes);

  /** Calculates the average events-per-second rate accounted during the last 5 minutes. */
  double eventsPerSecondInLast5Minutes();

  /** Calculates the average events-per-second rate accounted during the last 30 minutes. */
  double eventsPerSecondInLast30Minutes();
}
