package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.fail;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * The checker thread of {@link PostponedRun} is the only thing that drives deferred work once no
 * more events arrive. If a run throws and the thread dies silently, all pending deferred work is
 * stranded forever - seen in the wild as "deferred span UPDATE did not flush within deadline".
 */
class PostponedRunTest {

  @Test
  void failedRunDoesNotKillDeferredExecution() throws Exception {
    AtomicInteger invocations = new AtomicInteger();
    PostponedRun postponedRun =
        new PostponedRun(
            () -> {
              if (invocations.incrementAndGet() == 1) {
                throw new RuntimeException("simulated failure of first run");
              }
            },
            this,
            Duration.ofMillis(10),
            Duration.ofMillis(50));

    postponedRun.postpone();
    postponedRun.postpone();

    await(
        "postponed runnable to be invoked again after a failed run", () -> invocations.get() >= 2);
  }

  @Test
  void failureIsRetriedEvenWithoutNewPostponements() throws Exception {
    AtomicInteger invocations = new AtomicInteger();
    PostponedRun postponedRun =
        new PostponedRun(
            () -> {
              if (invocations.incrementAndGet() <= 2) {
                throw new RuntimeException("simulated failure");
              }
            },
            this,
            Duration.ofMillis(10),
            Duration.ofMillis(50));

    postponedRun.postpone();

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
