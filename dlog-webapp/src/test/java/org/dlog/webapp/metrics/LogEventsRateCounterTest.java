package org.dlog.webapp.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicLong;
import org.dlog.webapp.metrics.impl.LogEventsRateCounterImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class LogEventsRateCounterTest {

  private static final long T0 = 1_700_000_000_000L;

  private AtomicLong nowMillis;
  private LogEventsRateCounter counter;

  @BeforeEach
  public void setUp() {
    nowMillis = new AtomicLong(T0);
    counter = new LogEventsRateCounterImpl(nowMillis::get);
  }

  @Test
  public void testCountsAreZeroWhenNoEventsRecorded() {
    // When
    long ret5m = counter.countInLastMinutes(nowMillis.get(), 5);
    long ret30m = counter.countInLastMinutes(nowMillis.get(), 30);

    // Then
    assertEquals(0, ret5m);
    assertEquals(0, ret30m);
    assertEquals(0, counter.countInLast5Minutes());
    assertEquals(0, counter.countInLast30Minutes());
  }

  @Test
  public void testAccumulatesMultipleEventsInSameMinute() {
    // When
    for (int i = 0; i < 7; i++) {
      counter.recordEvent(T0);
    }

    // Then
    assertEquals(7, counter.countInLastMinutes(T0, 5));
    assertEquals(7, counter.countInLastMinutes(T0, 30));
  }

  @Test
  public void testCountsEventsAcrossWindowBoundaries() {
    // Given: 2 events 10 minutes apart
    counter.recordEvent(T0);
    long minute10 = T0 + 10 * LogEventsRateCounter.MILLIS_PER_MINUTE;
    nowMillis.set(minute10);
    counter.recordEvent(minute10);

    // When/Then: both are within a 15 minutes window queried at the moment of the last event
    assertEquals(2, counter.countInLastMinutes(minute10, 15));

    // Then: only the most recent one is within the 5 minutes window
    assertEquals(1, counter.countInLastMinutes(minute10, 5));
  }

  @Test
  public void testExactlyFullWindowBoundaryIsInclusive() {
    // Given: event recorded at the minute of T0
    counter.recordEvent(T0);

    // When/Then: the bucket of that minute is the oldest one covered by a 5 minutes window
    long withinWindow = T0 + 4 * LogEventsRateCounter.MILLIS_PER_MINUTE;
    assertEquals(1, counter.countInLastMinutes(withinWindow, 5));

    // Then: one minute later it falls out of the window
    long outOfWindow = T0 + 5 * LogEventsRateCounter.MILLIS_PER_MINUTE;
    assertEquals(0, counter.countInLastMinutes(outOfWindow, 5));
  }

  @Test
  public void testConvenienceWindowMethodsUseInjectedClock() {
    // Given: clock is moved forward to 10 minutes after the event
    counter.recordEvent(T0);
    nowMillis.set(T0 + 10 * LogEventsRateCounter.MILLIS_PER_MINUTE);

    // When/Then: event is out of the 5 minutes window, but still within the 30 minutes window
    assertEquals(0, counter.countInLast5Minutes());
    assertEquals(1, counter.countInLast30Minutes());

    // Then: after 30 more minutes it is out of both windows
    nowMillis.set(T0 + 40 * LogEventsRateCounter.MILLIS_PER_MINUTE);
    assertEquals(0, counter.countInLast5Minutes());
    assertEquals(0, counter.countInLast30Minutes());
  }

  @Test
  public void testStaleBucketIsResetOnTimeJump() {
    // Given: small capacity buffer which will wrap around
    LogEventsRateCounter smallCounter = new LogEventsRateCounterImpl(nowMillis::get, 4);
    smallCounter.recordEvent(T0);
    assertEquals(1, smallCounter.countInLastMinutes(T0, 4));

    // When: time jumps so that the same buffer cell is reused for a newer minute
    long jumped = T0 + 4 * LogEventsRateCounter.MILLIS_PER_MINUTE;
    smallCounter.recordEvent(jumped);

    // Then: stale event is gone, only the new one is reported
    assertEquals(1, smallCounter.countInLastMinutes(jumped, 4));
    assertEquals(
        1, smallCounter.countInLastMinutes(jumped + 3 * LogEventsRateCounter.MILLIS_PER_MINUTE, 4));
    // And once it is out of the window -- nothing is reported
    assertEquals(
        0, smallCounter.countInLastMinutes(jumped + 4 * LogEventsRateCounter.MILLIS_PER_MINUTE, 4));
  }

  @Test
  public void testWindowLargerThanCapacityCountsOnlyBufferedMinutes() {
    // Given: buffer of 4 minutes capacity
    LogEventsRateCounter smallCounter = new LogEventsRateCounterImpl(nowMillis::get, 4);

    // When: events recorded at minutes of T0 and T0 + 2min, queried 2 minutes later
    smallCounter.recordEvent(T0);
    smallCounter.recordEvent(T0 + 2 * LogEventsRateCounter.MILLIS_PER_MINUTE);
    long now = T0 + 2 * LogEventsRateCounter.MILLIS_PER_MINUTE;

    // Then: window of 60 minutes is capped to capacity, only 2 events are in the buffer
    assertEquals(2, smallCounter.countInLastMinutes(now, 60));
  }

  @Test
  public void testEventsInEveryMinuteOfTheWindowAreSummed() {
    // When: 3 events per minute for 5 consecutive minutes
    for (int minute = 0; minute < 5; minute++) {
      for (int i = 0; i < 3; i++) {
        counter.recordEvent(T0 + minute * LogEventsRateCounter.MILLIS_PER_MINUTE);
      }
    }

    // Then: total is 15 for a window covering all of them
    assertEquals(
        15, counter.countInLastMinutes(T0 + 4 * LogEventsRateCounter.MILLIS_PER_MINUTE, 5));
    // And 6 for a window covering only the last two minutes
    assertEquals(6, counter.countInLastMinutes(T0 + 4 * LogEventsRateCounter.MILLIS_PER_MINUTE, 2));
  }

  @Test
  public void testEventsPerSecondIsZeroWhenNoEventsRecorded() {
    // When/Then
    assertEquals(0, counter.eventsPerSecondInLastMinutes(nowMillis.get(), 5), 0.0001);
    assertEquals(0, counter.eventsPerSecondInLastMinutes(nowMillis.get(), 30), 0.0001);
    assertEquals(0, counter.eventsPerSecondInLast5Minutes(), 0.0001);
    assertEquals(0, counter.eventsPerSecondInLast30Minutes(), 0.0001);
  }

  @Test
  public void testEventsPerSecondUsesEarliestAccountedBucketNotConstantWindow() {
    // Given: 7 events recorded at T0 which is 20s into its minute
    for (int i = 0; i < 7; i++) {
      counter.recordEvent(T0);
    }

    // When/Then: denominator is the period since the start of the earliest accounted bucket (20s),
    // not the constant 5 or 30 minutes window
    assertEquals(7.0 / 20.0, counter.eventsPerSecondInLastMinutes(T0, 5), 0.0001);
    assertEquals(7.0 / 20.0, counter.eventsPerSecondInLastMinutes(T0, 30), 0.0001);
  }

  @Test
  public void testEventsPerSecondWithSteadyTrafficQueriedMidWindow() {
    // When: 3 events per minute recorded during 5 consecutive minutes, queried 30s into the 5th
    // minute
    for (int minute = 0; minute < 5; minute++) {
      for (int i = 0; i < 3; i++) {
        counter.recordEvent(T0 + minute * LogEventsRateCounter.MILLIS_PER_MINUTE);
      }
    }
    long now = T0 + 4 * LogEventsRateCounter.MILLIS_PER_MINUTE + 30_000;

    // Then: 15 events accounted from the start of the oldest covered bucket which began 290s ago
    // (20s before T0) -- instead of the constant 300s window
    assertEquals(15, counter.countInLastMinutes(now, 5));
    assertEquals(15.0 / 290.0, counter.eventsPerSecondInLastMinutes(now, 5), 0.0001);
  }

  @Test
  public void testEventsPerSecondEarliestIsScopedPerWindow() {
    // Given: sparse events at T0 and 10 minutes later
    counter.recordEvent(T0);
    long minute10 = T0 + 10 * LogEventsRateCounter.MILLIS_PER_MINUTE;
    nowMillis.set(minute10);
    counter.recordEvent(minute10);

    // When: queried 30s after the last event
    long now = minute10 + 30_000;

    // Then: 5 minutes window accounts only the recent event; denominator is the period since the
    // start of its bucket which began 50s ago
    assertEquals(1, counter.countInLastMinutes(now, 5));
    assertEquals(1.0 / 50.0, counter.eventsPerSecondInLastMinutes(now, 5), 0.0001);

    // Then: 30 minutes window accounts both events from the start of the oldest bucket
    assertEquals(2, counter.countInLastMinutes(now, 30));
    assertEquals(2.0 / 650.0, counter.eventsPerSecondInLastMinutes(now, 30), 0.0001);
  }

  @Test
  public void testEventsPerSecondIsZeroWhenEventsFallOutOfWindowButStaleBucketsRemain() {
    // Given: one event recorded, clock moved 10 minutes ahead -- the event is out of the 5 minutes
    // window, but its stale bucket is still in the buffer
    counter.recordEvent(T0);
    nowMillis.set(T0 + 10 * LogEventsRateCounter.MILLIS_PER_MINUTE);

    // When/Then: 5 minutes window has no accounted events -- rate is 0
    assertEquals(0, counter.countInLast5Minutes());
    assertEquals(0, counter.eventsPerSecondInLast5Minutes(), 0.0001);

    // Then: 30 minutes window still accounts the event, denominator is the period since the start
    // of its bucket: 10 minutes + 20s
    assertEquals(1, counter.countInLast30Minutes());
    assertEquals(1.0 / 620.0, counter.eventsPerSecondInLast30Minutes(), 0.0001);
  }

  @Test
  public void testEventsPerSecondDenominatorIsClampedToOneSecond() {
    // Given: 7 events recorded at T0, queried exactly at the start of the earliest accounted
    // bucket (T0 - 20s is still within the same one-minute bucket)
    for (int i = 0; i < 7; i++) {
      counter.recordEvent(T0);
    }
    long bucketStart = T0 - 20_000;

    // When/Then: period since the bucket start is 0 -- denominator is clamped to 1 second
    assertEquals(7.0, counter.eventsPerSecondInLastMinutes(bucketStart, 5), 0.0001);
  }
}
