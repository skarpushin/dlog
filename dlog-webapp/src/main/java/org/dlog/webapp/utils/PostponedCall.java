package org.dlog.webapp.utils;

import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Utility class that implements logic of postponing some operation on subjects of the same type.
 *
 * <p>You need to periodically call {@link #processIfDue()} so that actions can be called if it is
 * time to do so.
 *
 * <p>And you can call {@link #processNow()} to immediately check if any actions needs to be taken.
 * This can be used together with {@link PostponedRun}
 *
 * @param <TKey>
 * @param <TSubject>
 */
public class PostponedCall<TKey, TSubject> {
  private static final Logger log = LoggerFactory.getLogger(PostponedCall.class);

  private final Map<TKey, DelayedItem<TSubject>> items = new HashMap<>();
  private final long maxAgeMillis;
  private final BiConsumer<TKey, TSubject> actionHandler;
  private final long processingIntervalMillis;
  private long lastProcessedAt = 0;

  /**
   * @param actionHandler action handler to invoke after specified delay elapsed
   * @param maxAge how long to wait (on subject basis) before invoking actionHandler
   * @param processingInterval how often to even check if action needs to be taken.
   */
  public PostponedCall(
      BiConsumer<TKey, TSubject> actionHandler, Duration maxAge, Duration processingInterval) {
    this.maxAgeMillis = maxAge.toMillis();
    this.actionHandler = actionHandler;
    this.processingIntervalMillis = processingInterval.toMillis();
  }

  /**
   * Delay call on subject
   *
   * @param key subject key
   * @param subject subject value (with each call new value will replace previous value)
   */
  public void postpone(TKey key, TSubject subject) {
    DelayedItem<TSubject> item = items.get(key);
    long expiresAt = System.currentTimeMillis() + maxAgeMillis;
    if (item == null) {
      items.put(key, new DelayedItem<>(expiresAt, subject));
    } else {
      item.expiresAt = expiresAt;
      item.subject = subject;
    }
  }

  /**
   * Process postponed calls but only if enough time has elapsed. "Enough" is evaluated based on
   * "processingInterval" passed into constructor
   */
  public void processIfDue() {
    long now = System.currentTimeMillis();
    if (lastProcessedAt + processingIntervalMillis < now) {
      lastProcessedAt = now;
      processNow();
    }
  }

  /** Processed postponed calls */
  public void processNow() {
    long now = System.currentTimeMillis();

    for (Iterator<Map.Entry<TKey, DelayedItem<TSubject>>> iter = items.entrySet().iterator();
        iter.hasNext(); ) {
      Map.Entry<TKey, DelayedItem<TSubject>> entry = iter.next();
      DelayedItem<TSubject> value = entry.getValue();

      if (value.isExpired(now)) {
        try {
          actionHandler.accept(entry.getKey(), value.subject);
          iter.remove();
        } catch (Exception e) {
          // A single failed flush must not abort the pass: the failed item stays queued so it
          // is retried on the next pass, and the remaining items still get processed.
          log.warn(
              "Deferred action for key \"{}\" failed, will retry on next pass", entry.getKey(), e);
        }
      }
    }
  }

  private static class DelayedItem<TSubject> {
    long expiresAt;
    TSubject subject;

    public DelayedItem(long expiresAt, TSubject subject) {
      this.expiresAt = expiresAt;
      this.subject = subject;
    }

    public boolean isExpired(long timestampNow) {
      return timestampNow > expiresAt;
    }
  }
}
