package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * The checker thread of {@link IdleTrigger} is the only thing that drives deferred work once no
 * more events arrive. If a run throws and the thread dies silently, all pending deferred work is
 * stranded forever, which was seen in the wild as the message "deferred span UPDATE did not flush
 * within deadline".
 */
class IdleTriggerTest {

  @Test
  void failedRunDoesNotKillDeferredExecution() throws Exception {
    AtomicInteger invocations = new AtomicInteger();
    IdleTrigger idleTrigger =
        new IdleTrigger(
            "idle-trigger-test",
            () -> {
              if (invocations.incrementAndGet() == 1) {
                throw new RuntimeException("simulated failure of first run");
              }
            },
            this,
            Duration.ofMillis(10),
            Duration.ofMillis(50));

    idleTrigger.postpone();
    idleTrigger.postpone();

    await(
        "postponed runnable to be invoked again after a failed run", () -> invocations.get() >= 2);
  }

  @Test
  void checkerThread_carriesTheGivenName() {
    // GIVEN
    String threadName = "dlog-persist-shard-0-span";

    // WHEN
    new IdleTrigger(threadName, () -> {}, this, Duration.ofMinutes(1), Duration.ofMinutes(1));

    // THEN
    assertTrue(
        Thread.getAllStackTraces().keySet().stream()
            .anyMatch(thread -> thread.getName().equals(threadName)),
        "The checker thread should be found by its name");
  }

  @Test
  void failureIsRetriedEvenWithoutNewPostponements() throws Exception {
    AtomicInteger invocations = new AtomicInteger();
    IdleTrigger idleTrigger =
        new IdleTrigger(
            "idle-trigger-test",
            () -> {
              if (invocations.incrementAndGet() <= 2) {
                throw new RuntimeException("simulated failure");
              }
            },
            this,
            Duration.ofMillis(10),
            Duration.ofMillis(50));

    idleTrigger.postpone();

    await("postponed runnable to succeed after repeated failures", () -> invocations.get() >= 3);
  }

  private static void await(String description, BooleanSupplier condition)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + 5_000;
    while (System.currentTimeMillis() < deadline) {
      if (condition.getAsBoolean()) {
        return;
      }
      Thread.sleep(20);
    }
    fail("Timed out waiting for " + description);
  }
}
