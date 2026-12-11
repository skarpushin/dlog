package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/**
 * A single failing flush must not take down the whole deferred flush pass: the remaining items
 * still need to be processed and the failed item has to be retried on the next pass, otherwise
 * pending updates are stranded (observed as "deferred span UPDATE did not flush within deadline").
 */
class PostponedCallTest {

  @Test
  void failingItemDoesNotPreventRemainingItemsFromBeingProcessed() throws Exception {
    List<String> attempted = new CopyOnWriteArrayList<>();
    PostponedCall<String, String> postponedCall =
        new PostponedCall<>(
            (key, subject) -> {
              attempted.add(key);
              if ("bad".equals(key)) {
                throw new RuntimeException("simulated flush failure");
              }
            },
            Duration.ofMillis(10),
            Duration.ofMillis(10));
    postponedCall.postpone("bad", "bad");
    postponedCall.postpone("good", "good");

    Thread.sleep(50); // let items expire

    assertDoesNotThrow(postponedCall::processNow);
    assertTrue(attempted.contains("good"), "healthy item must be processed despite failed item");
  }

  @Test
  void failedItemIsRetriedOnNextPass() throws Exception {
    List<String> attempted = new CopyOnWriteArrayList<>();
    PostponedCall<String, String> postponedCall =
        new PostponedCall<>(
            (key, subject) -> {
              long attemptNo = attempted.stream().filter(k -> k.equals(key)).count() + 1;
              attempted.add(key);
              if (attemptNo < 2) {
                throw new RuntimeException("simulated flush failure on first attempt");
              }
            },
            Duration.ofMillis(10),
            Duration.ofMillis(10));
    postponedCall.postpone("item", "item");

    Thread.sleep(50); // let item expire

    assertDoesNotThrow(postponedCall::processNow);
    assertDoesNotThrow(postponedCall::processNow);
    assertEquals(2, attempted.stream().filter(k -> k.equals("item")).count());
  }
}
