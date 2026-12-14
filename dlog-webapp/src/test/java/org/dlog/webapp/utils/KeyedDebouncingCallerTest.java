package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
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
 */
class KeyedDebouncingCallerTest {

  @Test
  void failingItemDoesNotPreventRemainingItemsFromBeingProcessed() throws Exception {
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

    Thread.sleep(50); // let items expire

    assertDoesNotThrow(keyedDebouncingCaller::processExpired);
    assertTrue(attempted.contains("good"), "healthy item must be processed despite failed item");
  }

  @Test
  void failedItemIsRetriedOnNextPass() throws Exception {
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

    Thread.sleep(50); // let item expire

    assertDoesNotThrow(keyedDebouncingCaller::processExpired);
    Thread.sleep(15); // first retry is scheduled after one processing interval
    assertDoesNotThrow(keyedDebouncingCaller::processExpired);
    assertEquals(2, attempted.stream().filter(k -> k.equals("item")).count());
  }

  @Test
  void persistentlyFailingItemIsGivenUpOnAfterMaxAttempts() throws Exception {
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

    Thread.sleep(50); // let item expire

    // First attempt, then run passes long enough to cover the whole backoff chain
    // (10+20+...+2560ms with the 10ms base interval, capped well below 5 minutes)
    assertDoesNotThrow(keyedDebouncingCaller::processExpired);
    long deadline = System.currentTimeMillis() + 15_000;
    while (attempts.get() < KeyedDebouncingCaller.MAX_ATTEMPTS
        && System.currentTimeMillis() < deadline) {
      Thread.sleep(20);
      assertDoesNotThrow(keyedDebouncingCaller::processExpired);
    }

    assertEquals(
        KeyedDebouncingCaller.MAX_ATTEMPTS,
        attempts.get(),
        "item must be retried exactly MAX_ATTEMPTS times");

    // After give-up the item is dropped: no more attempts happen even with more passes
    Thread.sleep(50);
    assertDoesNotThrow(keyedDebouncingCaller::processExpired);
    assertEquals(
        KeyedDebouncingCaller.MAX_ATTEMPTS, attempts.get(), "dropped item must not be retried");
  }

  @Test
  void healthyItemIsProcessedWhileAnotherItemIsInTheBackoffStage() throws Exception {
    // An item in backoff must not block processing of other items in the same pass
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

    Thread.sleep(50);

    assertDoesNotThrow(keyedDebouncingCaller::processExpired);
    assertTrue(processed.contains("healthy"));
    Thread.sleep(15);
    assertDoesNotThrow(keyedDebouncingCaller::processExpired);
    assertEquals(1, processed.size(), "healthy item must be processed exactly once");
  }

  @Test
  void pendingItemsAreCappedAndTheOldestOneIsEvicted() throws Exception {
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
    assertDoesNotThrow(keyedDebouncingCaller::processExpired);

    // a 4th key over the cap must evict "a" (the oldest) and still be accepted
    keyedDebouncingCaller.postpone("d", "d");
    // re-postponing an existing key must not evict anything
    keyedDebouncingCaller.postpone("b", "b2");

    Thread.sleep(50); // let "d" expire
    long deadline = System.currentTimeMillis() + 15_000;
    while (System.currentTimeMillis() < deadline) {
      assertDoesNotThrow(keyedDebouncingCaller::processExpired);
      long totalAttemptsOfSurvivors = attempted.stream().filter(k -> !k.equals("a")).count();
      if (totalAttemptsOfSurvivors >= 3 * KeyedDebouncingCaller.MAX_ATTEMPTS) {
        break;
      }
      Thread.sleep(20);
    }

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
      keyedDebouncingCaller.processExpired();
    }

    Thread.sleep(850); // the key is still being updated more often than quietPeriod
    keyedDebouncingCaller.processExpired();
    assertEquals(List.of("value-5"), handled);

    keyedDebouncingCaller.postpone("key", "fresh");
    keyedDebouncingCaller.processExpired();
    assertEquals(1, handled.size(), "a new pending item must get a fresh maximum-wait deadline");

    Thread.sleep(1_050);
    keyedDebouncingCaller.processExpired();
    assertEquals(List.of("value-5", "fresh"), handled);
  }
}
