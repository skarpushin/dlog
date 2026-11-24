package org.dlog.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.junit.jupiter.api.Test;

class TraceMetricsTest {

  @Test
  void countsEventsAndUtf8BytesOfKnownInput() throws Exception {
    TraceMetrics metrics = new TraceMetrics();
    metrics.update("hello");
    metrics.update("мир"); // multi-byte: 3 chars but 6 UTF-8 bytes

    assertEquals(2, metrics.getEventCount());
    assertEquals(5 + 6, metrics.getTotalMessagesLength());
    assertEquals(expectedHash("hello", "мир"), metrics.messagesHash());
  }

  @Test
  void nullMessageIsTreatedAsEmpty() throws Exception {
    TraceMetrics metrics = new TraceMetrics();
    metrics.update(null);

    assertEquals(1, metrics.getEventCount());
    assertEquals(0, metrics.getTotalMessagesLength());
    assertEquals(expectedHash(""), metrics.messagesHash());
  }

  @Test
  void emptyMetricsProduceHashOfNothing() throws Exception {
    TraceMetrics metrics = new TraceMetrics();

    assertEquals(0, metrics.getEventCount());
    assertEquals(0, metrics.getTotalMessagesLength());
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    assertEquals(toHex(digest.digest()), metrics.messagesHash());
  }

  @Test
  void newlineSeparatorMakesSplitsUnambiguous() {
    // Without the '\n' separator after each message, ("ab","c") and ("a","bc") would hash alike
    TraceMetrics splitAfterB = new TraceMetrics();
    splitAfterB.update("ab");
    splitAfterB.update("c");
    TraceMetrics splitAfterA = new TraceMetrics();
    splitAfterA.update("a");
    splitAfterA.update("bc");

    assertNotEquals(splitAfterB.messagesHash(), splitAfterA.messagesHash());
  }

  @Test
  void hashMatchesGeneratorStyleComputation() throws Exception {
    // The exact computation TraceGenerator performed before TraceMetrics was factored out
    String[] messages = {"first message", "second message", "third message"};
    TraceMetrics metrics = new TraceMetrics();
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    for (String message : messages) {
      digest.update(message.getBytes(StandardCharsets.UTF_8));
      digest.update((byte) '\n');
      metrics.update(message);
    }

    assertEquals(toHex(digest.digest()), metrics.messagesHash());
    assertEquals(messages.length, metrics.getEventCount());
  }

  private static String expectedHash(String... messages) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    for (String message : messages) {
      digest.update(message.getBytes(StandardCharsets.UTF_8));
      digest.update((byte) '\n');
    }
    return toHex(digest.digest());
  }

  private static String toHex(byte[] bytes) {
    StringBuilder hex = new StringBuilder(bytes.length * 2);
    for (byte b : bytes) {
      hex.append(String.format("%02x", b));
    }
    return hex.toString();
  }
}
