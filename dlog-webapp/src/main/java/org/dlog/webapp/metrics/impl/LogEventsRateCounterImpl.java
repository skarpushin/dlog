package org.dlog.webapp.metrics.impl;

import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.LongSupplier;
import org.dlog.webapp.metrics.LogEventsRateCounter;

/** Keeps one count per minute in a ring buffer sized to the capacity given to the constructor. */
public class LogEventsRateCounterImpl implements LogEventsRateCounter {
  private final int capacityMinutes;
  private final AtomicLongArray bucketEpochMinutes;
  private final AtomicLongArray bucketCounts;
  private final LongSupplier clock;

  public LogEventsRateCounterImpl(LongSupplier clock) {
    this(clock, DEFAULT_CAPACITY_MINUTES);
  }

  public LogEventsRateCounterImpl(LongSupplier clock, int capacityMinutes) {
    this.capacityMinutes = capacityMinutes;
    this.bucketEpochMinutes = new AtomicLongArray(capacityMinutes);
    this.bucketCounts = new AtomicLongArray(capacityMinutes);
    this.clock = clock;
  }

  @Override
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

  @Override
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

  @Override
  public long countInLast5Minutes() {
    return countInLastMinutes(clock.getAsLong(), 5);
  }

  @Override
  public long countInLast30Minutes() {
    return countInLastMinutes(clock.getAsLong(), 30);
  }

  @Override
  public long findEarliestEventMillis(long nowMillis, int windowMinutes) {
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

  @Override
  public double eventsPerSecondInLastMinutes(long nowMillis, int windowMinutes) {
    long events = countInLastMinutes(nowMillis, windowMinutes);
    if (events == 0) {
      return 0;
    }
    long earliestEventMillis = findEarliestEventMillis(nowMillis, windowMinutes);
    if (earliestEventMillis < 0) {
      return 0;
    }
    double accountedSeconds = (nowMillis - earliestEventMillis) / 1000.0;
    return events / Math.max(1.0, accountedSeconds);
  }

  @Override
  public double eventsPerSecondInLast5Minutes() {
    return eventsPerSecondInLastMinutes(clock.getAsLong(), 5);
  }

  @Override
  public double eventsPerSecondInLast30Minutes() {
    return eventsPerSecondInLastMinutes(clock.getAsLong(), 30);
  }

  private int bucketIndex(long epochMinute) {
    return (int) Math.floorMod(epochMinute, capacityMinutes);
  }
}
