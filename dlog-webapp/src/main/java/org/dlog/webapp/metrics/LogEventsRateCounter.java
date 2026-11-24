package org.dlog.webapp.metrics;

import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.LongSupplier;

/**
 * Accumulates count of log events per minute, maintaining ring buffer of per-minute buckets. It is
 * able to answer instantly: how many events were received during last N minutes (up to capacity of
 * the buffer, e.g.: 5 minutes and 30 minutes)
 *
 * <p>It is also able to answer instantly the average events-per-second rate accounted during such
 * window: the denominator is resolved from the earliest accounted event instead of the constant
 * whole-window size, so the rate is not underestimated when accounted events cover only part of the
 * window (e.g.: application just started or traffic just resumed)
 *
 * <p>Designed to be called from a single thread (log events persisting thread), but is safe to use
 * from multiple threads thanks to {@link AtomicLongArray}.
 */
public class LogEventsRateCounter {
  public static final int DEFAULT_CAPACITY_MINUTES = 30;

  public static final long MILLIS_PER_MINUTE = 60 * 1000L;

  private final int capacityMinutes;
  private final AtomicLongArray bucketEpochMinutes;
  private final AtomicLongArray bucketCounts;
  private final LongSupplier clock;

  public LogEventsRateCounter(LongSupplier clock) {
    this(clock, DEFAULT_CAPACITY_MINUTES);
  }

  public LogEventsRateCounter(LongSupplier clock, int capacityMinutes) {
    this.capacityMinutes = capacityMinutes;
    this.bucketEpochMinutes = new AtomicLongArray(capacityMinutes);
    this.bucketCounts = new AtomicLongArray(capacityMinutes);
    this.clock = clock;
  }

  /**
   * Registers arrival of one log event at given time
   *
   * @param nowMillis epoch millis of the moment when event arrived
   */
  public void recordEvent(long nowMillis) {
    long nowMinute = Math.floorDiv(nowMillis, MILLIS_PER_MINUTE);
    int index = bucketIndex(nowMinute);
    if (bucketEpochMinutes.get(index) != nowMinute) {
      bucketEpochMinutes.set(index, nowMinute);
      bucketCounts.set(index, 1);
    } else {
      bucketCounts.incrementAndGet(index);
    }
  }

  /**
   * @param nowMillis epoch millis of the current time
   * @param windowMinutes size of the time window (in minutes) to count events for
   * @return count of events recorded during last windowMinutes one-minute buckets, including the
   *     current (possibly partial) one
   */
  public long countInLastMinutes(long nowMillis, int windowMinutes) {
    long nowMinute = Math.floorDiv(nowMillis, MILLIS_PER_MINUTE);
    int bucketsToScan = Math.min(windowMinutes, capacityMinutes);
    long ret = 0;
    for (int i = 0; i < bucketsToScan; i++) {
      long minute = nowMinute - i;
      int index = bucketIndex(minute);
      if (bucketEpochMinutes.get(index) == minute) {
        ret += bucketCounts.get(index);
      }
    }
    return ret;
  }

  /**
   * @return count of events recorded during the last 5 minutes
   */
  public long countInLast5Minutes() {
    return countInLastMinutes(clock.getAsLong(), 5);
  }

  /**
   * @return count of events recorded during the last 30 minutes
   */
  public long countInLast30Minutes() {
    return countInLastMinutes(clock.getAsLong(), 30);
  }

  /**
   * @param nowMillis epoch millis of the current time
   * @param windowMinutes size of the time window (in minutes) to find the earliest event for
   * @return epoch millis of the start of the earliest one-minute bucket which has accounted events
   *     within the window, -1 when there are no accounted events in the window. Note: exact event
   *     time within the minute is not tracked, the start of its bucket is used instead
   */
  public long getEarliestEventMillis(long nowMillis, int windowMinutes) {
    long nowMinute = Math.floorDiv(nowMillis, MILLIS_PER_MINUTE);
    int bucketsToScan = Math.min(windowMinutes, capacityMinutes);
    for (int i = bucketsToScan - 1; i >= 0; i--) {
      long minute = nowMinute - i;
      int index = bucketIndex(minute);
      if (bucketEpochMinutes.get(index) == minute) {
        return minute * MILLIS_PER_MINUTE;
      }
    }
    return -1;
  }

  /**
   * @param nowMillis epoch millis of the current time
   * @param windowMinutes size of the time window (in minutes) to calculate the rate for
   * @return average count of events per second accounted during the window. The denominator is the
   *     period actually covered by accounted events: from the start of the earliest one-minute
   *     bucket with events until nowMillis (but at least 1 second), not the constant whole-window
   *     size. Returns 0 when there are no accounted events in the window
   */
  public double eventsPerSecondInLastMinutes(long nowMillis, int windowMinutes) {
    long events = countInLastMinutes(nowMillis, windowMinutes);
    if (events == 0) {
      return 0;
    }
    long earliestEventMillis = getEarliestEventMillis(nowMillis, windowMinutes);
    if (earliestEventMillis < 0) {
      return 0;
    }
    double accountedSeconds = (nowMillis - earliestEventMillis) / 1000.0;
    return events / Math.max(1.0, accountedSeconds);
  }

  /**
   * @return average count of events per second accounted during the last 5 minutes
   */
  public double eventsPerSecondInLast5Minutes() {
    return eventsPerSecondInLastMinutes(clock.getAsLong(), 5);
  }

  /**
   * @return average count of events per second accounted during the last 30 minutes
   */
  public double eventsPerSecondInLast30Minutes() {
    return eventsPerSecondInLastMinutes(clock.getAsLong(), 30);
  }

  private int bucketIndex(long epochMinute) {
    return (int) Math.floorMod(epochMinute, capacityMinutes);
  }
}
