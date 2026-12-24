package org.dlog.webapp.utils;

import com.google.common.base.Preconditions;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Defers handling until a key has been quiet for the configured period, keeping only its latest
 * value. A value is also flushed after it has been pending for {@link #DEFAULT_MAX_WAIT}, even if
 * the key keeps receiving updates. Callers queue or replace a value with {@link #postpone(Object,
 * Object)}, then flush ready values with {@link #flushIfDue()} or schedule {@link #flushExpired()}
 * with {@link IdleTrigger}.
 *
 * <p>A value whose handler throws is handled again after a backoff delay, up to {@link
 * #MAX_ATTEMPTS} times in total. The oldest pending value is evicted if the queue reaches {@link
 * #DEFAULT_MAX_PENDING_ITEMS}. This class is not thread-safe; synchronize all access.
 *
 * @param <TKey> identifies a unit of pending work
 * @param <TSubject> latest value passed to the handler
 */
public class KeyedDebouncingCaller<TKey, TSubject> {
  private static final Logger log = LoggerFactory.getLogger(KeyedDebouncingCaller.class);

  /**
   * Holds how many times a value is offered to its handler in total before it is dropped. The
   * retries keep the values queued behind a temporary storage failure; the limit keeps a value
   * which fails for good from staying in the queue forever.
   */
  public static final int MAX_ATTEMPTS = 5;

  /** Holds the upper bound for the exponential retry backoff delay. */
  public static final Duration MAX_RETRY_BACKOFF = Duration.ofMinutes(1);

  /**
   * Holds the maximum time an item can wait before its first handling attempt, regardless of new
   * updates.
   */
  public static final Duration DEFAULT_MAX_WAIT = Duration.ofMinutes(1);

  /**
   * Holds the upper bound for the number of pending items. It is a safety valve for sustained
   * handler failures at high ingest rates; normal operation flushes items after {@code
   * quietPeriod}, so the cap is never approached. Worst-case memory is roughly cap × per-item size
   * (~1KB for a SpanRow subject), e.g. 25k items ≈ 25-40MB per instance.
   */
  public static final int DEFAULT_MAX_PENDING_ITEMS = 25_000;

  /** Holds how often the overflow of pending items is logged (to avoid log flooding). */
  private static final Duration EVICTION_WARN_INTERVAL = Duration.ofSeconds(30);

  private final Map<TKey, DelayedItem<TSubject>> items = new LinkedHashMap<>();

  /**
   * Holds how long a key must go without a new {@link #postpone} before it is ready. Each update
   * restarts this period, so a busy key keeps being deferred until {@link #maxWaitMillis} caps it.
   */
  private final long quietPeriodMillis;

  /**
   * Holds the longest time a key can stay pending, counted from its first {@link #postpone}, before
   * it is ready regardless of further updates. The retry backoff after a failure is not shortened
   * by it.
   */
  private final long maxWaitMillis;

  private final BiConsumer<TKey, TSubject> actionHandler;
  private final long processingIntervalMillis;
  private final int maxPendingItems;
  private long lastProcessedAt = 0;
  private long lastEvictionWarnAt = 0;

  /**
   * Creates a coalescer with a quiet period, a maximum wait, and a minimum interval between
   * processing checks. The maximum wait is {@link #DEFAULT_MAX_WAIT}.
   *
   * @param actionHandler handles a key and its latest value when ready
   * @param quietPeriod time without updates after which a key's latest value is ready
   * @param processingInterval minimum time between checks made by {@link #flushIfDue()}
   */
  public KeyedDebouncingCaller(
      BiConsumer<TKey, TSubject> actionHandler, Duration quietPeriod, Duration processingInterval) {
    this(
        actionHandler,
        quietPeriod,
        processingInterval,
        DEFAULT_MAX_PENDING_ITEMS,
        DEFAULT_MAX_WAIT);
  }

  /**
   * Creates the same coalescer as the primary constructor, with an explicit pending-item limit for
   * testing.
   */
  KeyedDebouncingCaller(
      BiConsumer<TKey, TSubject> actionHandler,
      Duration quietPeriod,
      Duration processingInterval,
      int maxPendingItems) {
    this(actionHandler, quietPeriod, processingInterval, maxPendingItems, DEFAULT_MAX_WAIT);
  }

  /**
   * Creates the same coalescer as the primary constructor, with explicit pending-item and
   * maximum-wait limits for testing.
   */
  KeyedDebouncingCaller(
      BiConsumer<TKey, TSubject> actionHandler,
      Duration quietPeriod,
      Duration processingInterval,
      int maxPendingItems,
      Duration maxWait) {
    Preconditions.checkArgument(maxPendingItems > 0, "maxPendingItems > 0");
    this.quietPeriodMillis = quietPeriod.toMillis();
    this.maxWaitMillis = maxWait.toMillis();
    this.actionHandler = actionHandler;
    this.processingIntervalMillis = processingInterval.toMillis();
    this.maxPendingItems = maxPendingItems;
  }

  /**
   * Queues a value for later handling, replacing the pending value for the same key and resetting
   * its quiet period. Updates do not extend the maximum wait measured from the first postpone.
   *
   * @param key identifies the pending work
   * @param subject latest value to pass to the handler
   */
  public void postpone(TKey key, TSubject subject) {
    DelayedItem<TSubject> item = items.get(key);
    long now = System.currentTimeMillis();
    if (item == null) {
      if (items.size() >= maxPendingItems) {
        evictOldestPendingItem();
      }
      long deadline = now + maxWaitMillis;
      long expiresAt = Math.min(now + quietPeriodMillis, deadline);
      items.put(key, new DelayedItem<>(expiresAt, deadline, subject));
    } else {
      long expiresAt = Math.min(now + quietPeriodMillis, item.deadline);
      item.expiresAt = item.attempts == 0 ? expiresAt : Math.max(item.expiresAt, expiresAt);
      item.subject = subject;
    }
  }

  /**
   * Flushes the ready values, but only if at least {@code processingInterval} has elapsed since the
   * last flush.
   */
  public void flushIfDue() {
    long now = System.currentTimeMillis();
    if (lastProcessedAt + processingIntervalMillis < now) {
      lastProcessedAt = now;
      flushExpired();
    }
  }

  /**
   * Flushes the values whose quiet period, maximum wait, or retry delay has elapsed.
   *
   * <p>A value whose handler throws stays pending and does not prevent the other ready values from
   * being handled. It is offered to its handler again after a backoff delay, and it is dropped once
   * it has failed {@link #MAX_ATTEMPTS} times, so that pending updates are neither stranded behind
   * one failing value nor kept in the queue without end.
   */
  public void flushExpired() {
    long now = System.currentTimeMillis();

    for (Iterator<Map.Entry<TKey, DelayedItem<TSubject>>> iter = items.entrySet().iterator();
        iter.hasNext(); ) {
      Map.Entry<TKey, DelayedItem<TSubject>> entry = iter.next();
      DelayedItem<TSubject> value = entry.getValue();
      if (!value.isExpired(now)) {
        continue;
      }
      try {
        actionHandler.accept(entry.getKey(), value.subject);
        iter.remove();
      } catch (Exception e) {
        rescheduleAfterFailure(entry.getKey(), value, now, e, iter);
      }
    }
  }

  /**
   * Keeps the failed value queued for a retry after a backoff delay, or drops it when it has used
   * all its {@link #MAX_ATTEMPTS} attempts.
   */
  private void rescheduleAfterFailure(
      TKey key,
      DelayedItem<TSubject> value,
      long now,
      Exception e,
      Iterator<Map.Entry<TKey, DelayedItem<TSubject>>> iter) {
    value.attempts++;
    if (value.attempts >= MAX_ATTEMPTS) {
      iter.remove();
      log.error(
          "Deferred action for key \"{}\" failed {} times, giving up on it",
          key,
          value.attempts,
          e);
      return;
    }
    long backoffMillis =
        Math.min(
            processingIntervalMillis * (1L << (value.attempts - 1)), MAX_RETRY_BACKOFF.toMillis());
    value.expiresAt = now + backoffMillis;
    log.warn(
        "Deferred action for key \"{}\" failed (attempt {}/{}), will retry in {} ms",
        key,
        value.attempts,
        MAX_ATTEMPTS,
        backoffMillis,
        e);
  }

  /** Makes room for a new pending item by dropping the least recently postponed one. */
  private void evictOldestPendingItem() {
    Iterator<Map.Entry<TKey, DelayedItem<TSubject>>> iter = items.entrySet().iterator();
    if (!iter.hasNext()) {
      return;
    }
    iter.next();
    iter.remove();

    long now = System.currentTimeMillis();
    if (now - lastEvictionWarnAt >= EVICTION_WARN_INTERVAL.toMillis()) {
      lastEvictionWarnAt = now;
      log.warn(
          "Pending deferred actions reached the cap of {} items, dropping the oldest ones"
              + " (is the action handler persistently failing?)",
          maxPendingItems);
    }
  }

  private static class DelayedItem<TSubject> {
    long expiresAt;
    final long deadline;
    int attempts = 0;
    TSubject subject;

    public DelayedItem(long expiresAt, long deadline, TSubject subject) {
      this.expiresAt = expiresAt;
      this.deadline = deadline;
      this.subject = subject;
    }

    public boolean isExpired(long timestampNow) {
      return timestampNow > expiresAt;
    }
  }
}
