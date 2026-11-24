package org.dlog.resilience;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Accumulates the per-trace reference metrics from a sequence of messages: event count, total
 * message length in UTF-8 bytes, and a SHA-256 hash over all messages where each message's UTF-8
 * bytes are followed by a {@code \n} separator.
 *
 * <p>Both run modes feed the exact same messages through this class - the generator at the slf4j
 * call sites and the verifier on the messages returned by DLog Web UI - so the hash and length
 * semantics of reference data and verification data are guaranteed to stay in lockstep.
 */
public class TraceMetrics {
  private final MessageDigest digest = newSha256();
  private long eventCount;
  private long totalMessagesLength;

  /** Feeds one message into the metrics. {@code null} messages are treated as empty. */
  public void update(String message) {
    byte[] messageBytes = (message == null ? "" : message).getBytes(StandardCharsets.UTF_8);
    totalMessagesLength += messageBytes.length;
    digest.update(messageBytes);
    digest.update((byte) '\n');
    eventCount++;
  }

  public long getEventCount() {
    return eventCount;
  }

  public long getTotalMessagesLength() {
    return totalMessagesLength;
  }

  /**
   * Returns the hex-encoded SHA-256 hash over all messages seen so far, where each message's UTF-8
   * bytes are followed by a {@code \n} separator. Finishes the digest, so no more messages may be
   * fed afterwards.
   */
  public String messagesHash() {
    return toHex(digest.digest());
  }

  private static MessageDigest newSha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
    }
  }

  private static String toHex(byte[] bytes) {
    StringBuilder hex = new StringBuilder(bytes.length * 2);
    for (byte b : bytes) {
      hex.append(String.format("%02x", b));
    }
    return hex.toString();
  }
}
