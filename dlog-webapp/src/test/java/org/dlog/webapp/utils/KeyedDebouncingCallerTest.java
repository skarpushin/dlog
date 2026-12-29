package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * A single failing flush must not take down the whole deferred flush pass: the remaining items
 * still need to be processed and the failed item has to be retried on the next pass, otherwise
 * pending updates are stranded (observed as "deferred span UPDATE did not flush within deadline").
 *
 * <p>A persistently failing flush must be retried with backoff and eventually given up on,
 * otherwise the pending items map grows without bounds under a long outage.
 *
 * <p>A batch handler must receive the values which are ready at the same flush together, and when
 * it fails, every one of them must be handed to its own handler, with the retries kept.
 *
 * <p>The value which is pending for a key must be readable while it waits for its handler, so that
 * a caller which does not keep it does not replace it with an older one.
 */
class KeyedDebouncingCallerTest {

  @Test
  void failingItemDoesNotPreventRemainingItemsFromBeingProcessed() throws Exception {
    // Given: "bad" always fails and "good" succeeds
    List<String> attempted = new CopyOnWriteArrayList<>();
    KeyedDebouncingCaller<String, String> keyedDebouncingCaller =
        new KeyedDebouncingCaller<>(
            (key, subject) -> {
              attempted.add(key);
              if ("bad".equals(key)) {
                throw new RuntimeException("simulated flush failure");
              }
            },
            Duration.ofMillis(10),
            Duration.ofMillis(10));
    keyedDebouncingCaller.postpone("bad", "bad");
    keyedDebouncingCaller.postpone("good", "good");

    // When: both items expire and the pass runs
    Thread.sleep(50); // let items expire
    assertDoesNotThrow(keyedDebouncingCaller::flushExpired);

    // Then: the healthy item was handled despite the failed one
    assertTrue(attempted.contains("good"), "healthy item must be processed despite failed item");
  }

  @Test
  void failedItemIsRetriedOnNextPass() throws Exception {
    // Given: the handler fails on its first attempt only
    List<String> attempted = new CopyOnWriteArrayList<>();
    KeyedDebouncingCaller<String, String> keyedDebouncingCaller =
        new KeyedDebouncingCaller<>(
            (key, subject) -> {
              long attemptNo = attempted.stream().filter(k -> k.equals(key)).count() + 1;
              attempted.add(key);
              if (attemptNo < 2) {
                throw new RuntimeException("simulated flush failure on first attempt");
              }
            },
            Duration.ofMillis(10),
            Duration.ofMillis(10));
    keyedDebouncingCaller.postpone("item", "item");

    // When: the first pass fails and the next pass runs after the retry delay
    Thread.sleep(50); // let item expire
    assertDoesNotThrow(keyedDebouncingCaller::flushExpired);
    Thread.sleep(15); // first retry is scheduled after one processing interval
    assertDoesNotThrow(keyedDebouncingCaller::flushExpired);

    // Then: the item was attempted twice, the second time successfully
    assertEquals(2, attempted.stream().filter(k -> k.equals("item")).count());
  }

  @Test
  void persistentlyFailingItemIsGivenUpOnAfterMaxAttempts() throws Exception {
    // Given: an item whose handler always fails
    AtomicInteger attempts = new AtomicInteger();
    KeyedDebouncingCaller<String, String> keyedDebouncingCaller =
        new KeyedDebouncingCaller<>(
            (key, subject) -> {
              attempts.incrementAndGet();
              throw new RuntimeException("simulated persistent flush failure");
            },
            Duration.ofMillis(10),
            Duration.ofMillis(10));
    keyedDebouncingCaller.postpone("doomed", "doomed");

    // When: passes run long enough to cover the whole backoff chain
    Thread.sleep(50); // let item expire
    // First attempt, then run passes long enough to cover the whole backoff chain
    // (10+20+...+2560ms with the 10ms base interval, capped well below 5 minutes)
    assertDoesNotThrow(keyedDebouncingCaller::flushExpired);
    long deadline = System.currentTimeMillis() + 15_000;
    while (attempts.get() < KeyedDebouncingCaller.MAX_ATTEMPTS
        && System.currentTimeMillis() < deadline) {
      Thread.sleep(20);
      assertDoesNotThrow(keyedDebouncingCaller::flushExpired);
    }

    // Then: the item was retried exactly MAX_ATTEMPTS times
    assertEquals(
        KeyedDebouncingCaller.MAX_ATTEMPTS,
        attempts.get(),
        "item must be retried exactly MAX_ATTEMPTS times");

    // And: after give-up the item is dropped, so more passes do not attempt it again
    Thread.sleep(50);
    assertDoesNotThrow(keyedDebouncingCaller::flushExpired);
    assertEquals(
        KeyedDebouncingCaller.MAX_ATTEMPTS, attempts.get(), "dropped item must not be retried");
  }

  @Test
  void healthyItemIsProcessedWhileAnotherItemIsInTheBackoffStage() throws Exception {
    // Given: one item whose handler always fails and one healthy item
    List<String> processed = new CopyOnWriteArrayList<>();
    KeyedDebouncingCaller<String, String> keyedDebouncingCaller =
        new KeyedDebouncingCaller<>(
            (key, subject) -> {
              if ("always-bad".equals(key)) {
                throw new RuntimeException("simulated flush failure");
              }
              processed.add(key);
            },
            Duration.ofMillis(10),
            Duration.ofMillis(10));
    keyedDebouncingCaller.postpone("always-bad", "x");
    keyedDebouncingCaller.postpone("healthy", "y");

    // When: the pass runs, then another pass runs while the failed item waits out its backoff
    Thread.sleep(50);
    assertDoesNotThrow(keyedDebouncingCaller::flushExpired);
    assertTrue(processed.contains("healthy"));
    Thread.sleep(15);
    assertDoesNotThrow(keyedDebouncingCaller::flushExpired);

    // Then: the healthy item was processed exactly once
    assertEquals(1, processed.size(), "healthy item must be processed exactly once");
  }

  @Test
  void latestValueOfAFailedItemIsTheOneHandledByANextPass() throws Exception {
    // Given: an item whose first handling failed
    List<String> handled = new CopyOnWriteArrayList<>();
    AtomicInteger failuresLeft = new AtomicInteger(1);
    KeyedDebouncingCaller<String, String> keyedDebouncingCaller =
        new KeyedDebouncingCaller<>(
            (key, subject) -> {
              if (failuresLeft.getAndDecrement() > 0) {
                throw new IllegalStateException("simulated flush failure");
              }
              handled.add(subject);
            },
            Duration.ofMillis(10),
            Duration.ofMillis(10));
    keyedDebouncingCaller.postpone("key", "value-1");
    Thread.sleep(50); // let the item expire
    assertDoesNotThrow(keyedDebouncingCaller::flushExpired);

    // When: the key receives a new value while its previous one is still pending
    keyedDebouncingCaller.postpone("key", "value-2");
    Thread.sleep(50); // the new value gets its own quiet period
    keyedDebouncingCaller.flushExpired();

    // Then: only the latest value is handled
    assertEquals(List.of("value-2"), handled);
  }

  @Test
  void pendingSubjectIsTheLatestPostponedValueUntilItsHandlerTookIt() throws Exception {
    // Given: a key postponed twice, and a handler which fails on its first attempt only
    AtomicInteger failuresLeft = new AtomicInteger(1);
    List<String> handled = new CopyOnWriteArrayList<>();
    KeyedDebouncingCaller<String, String> keyedDebouncingCaller =
        new KeyedDebouncingCaller<>(
            (key, subject) -> {
              if (failuresLeft.getAndDecrement() > 0) {
                throw new IllegalStateException("simulated flush failure");
              }
              handled.add(subject);
            },
            Duration.ofMillis(10),
            Duration.ofMillis(10));
    keyedDebouncingCaller.postpone("key", "value-1");
    keyedDebouncingCaller.postpone("key", "value-2");

    // When: the pending subject is read before any pass, after a failed pass, and after the pass
    // which succeeds
    String pendingBeforePass = keyedDebouncingCaller.findPendingSubject("key");
    String pendingOfUnknownKey = keyedDebouncingCaller.findPendingSubject("unknown");
    Thread.sleep(50); // let the value expire
    keyedDebouncingCaller.flushExpired();
    String pendingAfterFailedPass = keyedDebouncingCaller.findPendingSubject("key");
    Thread.sleep(15); // the retry is scheduled after one processing interval
    keyedDebouncingCaller.flushExpired();
    String pendingAfterSuccessfulPass = keyedDebouncingCaller.findPendingSubject("key");

    // Then: the latest postponed value is pending until its handler took it, nothing else is
    assertEquals("value-2", pendingBeforePass);
    assertNull(pendingOfUnknownKey);
    assertEquals("value-2", pendingAfterFailedPass);
    assertNull(pendingAfterSuccessfulPass);
    assertEquals(List.of("value-2"), handled);
  }

  @Test
  void pendingSubjectOfNullKeyIsRejected() {
    // Given: a coalescer without pending values
    KeyedDebouncingCaller<String, String> keyedDebouncingCaller =
        new KeyedDebouncingCaller<>(
            (key, subject) -> {}, Duration.ofMillis(10), Duration.ofMillis(10));

    // When: the pending subject of a null key is read
    NullPointerException ret =
        assertThrows(
            NullPointerException.class, () -> keyedDebouncingCaller.findPendingSubject(null));

    // Then: it is rejected, because a key always identifies pending work
    assertEquals("key must not be null", ret.getMessage());
  }

  @Test
  void pendingItemsAreCappedAndTheOldestOneIsEvicted() throws Exception {
    // Given: the cap is 3 and handling fails for every key
    List<String> attempted = new CopyOnWriteArrayList<>();
    KeyedDebouncingCaller<String, String> keyedDebouncingCaller =
        new KeyedDebouncingCaller<>(
            (key, subject) -> {
              attempted.add(key);
              throw new RuntimeException("simulated persistent flush failure");
            },
            Duration.ofMillis(10),
            Duration.ofMillis(10),
            3);

    // fill the cap completely and burn each item's first attempt (they all stay pending)
    keyedDebouncingCaller.postpone("a", "a");
    keyedDebouncingCaller.postpone("b", "b");
    keyedDebouncingCaller.postpone("c", "c");
    Thread.sleep(50); // let items expire
    assertDoesNotThrow(keyedDebouncingCaller::flushExpired);

    // When: a 4th key over the cap evicts "a" (the oldest) and an existing key is postponed again
    keyedDebouncingCaller.postpone("d", "d");
    // re-postponing an existing key must not evict anything
    keyedDebouncingCaller.postpone("b", "b2");

    Thread.sleep(50); // let "d" expire
    long deadline = System.currentTimeMillis() + 15_000;
    while (System.currentTimeMillis() < deadline) {
      assertDoesNotThrow(keyedDebouncingCaller::flushExpired);
      long totalAttemptsOfSurvivors = attempted.stream().filter(k -> !k.equals("a")).count();
      if (totalAttemptsOfSurvivors >= 3 * KeyedDebouncingCaller.MAX_ATTEMPTS) {
        break;
      }
      Thread.sleep(20);
    }

    // Then: the evicted item was dropped before the give-up limit, the others retried up to it
    assertFalse(
        attempted.stream().filter(k -> k.equals("a")).count() >= KeyedDebouncingCaller.MAX_ATTEMPTS,
        "evicted item must be dropped before reaching the give-up limit");
    for (String key : List.of("b", "c", "d")) {
      assertEquals(
          KeyedDebouncingCaller.MAX_ATTEMPTS,
          attempted.stream().filter(k -> k.equals(key)).count(),
          "item \"" + key + "\" must be retried exactly MAX_ATTEMPTS times");
    }
  }

  @Test
  void repeatedUpdatesCannotExtendMaximumWaitAndNextItemGetsFreshDeadline() throws Exception {
    // Given: a key updated more often than its quiet period
    assertEquals(Duration.ofMinutes(1), KeyedDebouncingCaller.DEFAULT_MAX_WAIT);

    List<String> handled = new CopyOnWriteArrayList<>();
    KeyedDebouncingCaller<String, String> keyedDebouncingCaller =
        new KeyedDebouncingCaller<>(
            (key, subject) -> handled.add(subject),
            Duration.ofSeconds(2),
            Duration.ofMillis(10),
            10,
            Duration.ofSeconds(1));

    keyedDebouncingCaller.postpone("key", "value-0");
    for (int i = 1; i <= 5; i++) {
      Thread.sleep(40);
      keyedDebouncingCaller.postpone("key", "value-" + i);
      keyedDebouncingCaller.flushExpired();
    }

    // When: the maximum wait has elapsed although the key keeps being updated
    Thread.sleep(850); // the key is still being updated more often than quietPeriod
    keyedDebouncingCaller.flushExpired();

    // Then: only the latest value was handled
    assertEquals(List.of("value-5"), handled);

    // And: a new pending item gets a fresh maximum-wait deadline
    keyedDebouncingCaller.postpone("key", "fresh");
    keyedDebouncingCaller.flushExpired();
    assertEquals(1, handled.size(), "a new pending item must get a fresh maximum-wait deadline");

    Thread.sleep(1_050);
    keyedDebouncingCaller.flushExpired();
    assertEquals(List.of("value-5", "fresh"), handled);
  }

  @Test
  void readyValuesGoToTheBatchHandlerTogetherAndLeaveTheQueue() throws Exception {
    // GIVEN a coalescer with a batch handler and three keys, of which the first was postponed twice
    List<Map<String, String>> batches = new CopyOnWriteArrayList<>();
    List<String> handledOneByOne = new CopyOnWriteArrayList<>();
    KeyedDebouncingCaller<String, String> keyedDebouncingCaller =
        new KeyedDebouncingCaller<>(
            batch -> batches.add(new LinkedHashMap<>(batch)),
            (key, subject) -> handledOneByOne.add(subject),
            Duration.ofMillis(10),
            Duration.ofMillis(10));
    keyedDebouncingCaller.postpone("a", "a1");
    keyedDebouncingCaller.postpone("b", "b1");
    keyedDebouncingCaller.postpone("c", "c1");
    keyedDebouncingCaller.postpone("a", "a2");
    Thread.sleep(50); // let the values expire

    // WHEN the expired values are flushed
    keyedDebouncingCaller.flushExpired();

    // THEN the batch handler got every key once, in the order of the first postponing, with the
    // latest value of "a", and no value was handed to the per-key handler
    assertEquals(1, batches.size(), "the ready values must go to the batch handler in one batch");
    assertEquals(List.of("a", "b", "c"), new ArrayList<>(batches.get(0).keySet()));
    assertEquals("a2", batches.get(0).get("a"));
    assertEquals("b1", batches.get(0).get("b"));
    assertEquals("c1", batches.get(0).get("c"));
    assertEquals(List.of(), handledOneByOne, "no value needs its own handler");

    // and the next flush finds nothing pending
    keyedDebouncingCaller.flushExpired();
    assertEquals(1, batches.size(), "a handled value must leave the queue");
  }

  @Test
  void failingBatchHandsEveryValueToItsOwnHandler() throws Exception {
    // GIVEN a batch handler which fails, and a per-key handler which fails for "bad" only
    AtomicInteger batchAttempts = new AtomicInteger();
    List<String> attempted = new CopyOnWriteArrayList<>();
    List<String> handled = new CopyOnWriteArrayList<>();
    KeyedDebouncingCaller<String, String> keyedDebouncingCaller =
        new KeyedDebouncingCaller<>(
            batch -> {
              batchAttempts.incrementAndGet();
              throw new IllegalStateException("simulated batch failure");
            },
            (key, subject) -> {
              attempted.add(key);
              if ("bad".equals(key)) {
                throw new IllegalStateException("simulated flush failure");
              }
              handled.add(subject);
            },
            Duration.ofMillis(10),
            Duration.ofMillis(10));
    keyedDebouncingCaller.postpone("bad", "bad-value");
    keyedDebouncingCaller.postpone("good-1", "value-1");
    keyedDebouncingCaller.postpone("good-2", "value-2");
    Thread.sleep(50); // let the values expire

    // WHEN the batch fails on two passes, the second one after the retry delay
    assertDoesNotThrow(keyedDebouncingCaller::flushExpired);
    Thread.sleep(15);
    assertDoesNotThrow(keyedDebouncingCaller::flushExpired);

    // THEN every value reached its own handler, the good ones are done, and "bad" keeps its retry
    assertEquals(2, batchAttempts.get(), "a later pass must try the batch handler again");
    assertEquals(List.of("value-1", "value-2"), handled);
    assertEquals(2, attempted.stream().filter(key -> key.equals("bad")).count());
    assertEquals(1, attempted.stream().filter(key -> key.equals("good-1")).count());
  }

  @Test
  void nullBatchHandlerIsRejected() {
    // GIVEN a coalescer which is created without a batch handler
    // WHEN it is created with a null batch handler
    NullPointerException ret =
        assertThrows(
            NullPointerException.class,
            () ->
                new KeyedDebouncingCaller<>(
                    null, (key, subject) -> {}, Duration.ofMillis(10), Duration.ofMillis(10)));

    // THEN the constructor rejects it, because only the constructor without a batch handler leaves
    // the values to the per-key handler
    assertEquals("batchActionHandler must not be null", ret.getMessage());
  }
}
