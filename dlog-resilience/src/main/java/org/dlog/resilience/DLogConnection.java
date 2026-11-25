package org.dlog.resilience;

import java.util.List;
import java.util.Timer;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.LogEventSenderConnectionStatus;
import org.dlog.client.appender.api.LogEventSenderMetrics;
import org.dlog.client.appender.sender.netty.LogEventSenderNettyImpl;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.io.LogEventDataIoGsonImpl;
import org.dlog.shared.netty.DLogCredentialsMapper;

/**
 * Netty-based {@link LogEventSender} wrapping the standard DLog client sender.
 *
 * <p>Why this class exists: {@code DLogAppender} does not create its own transport and must be
 * given a sender before {@code enable()}. In a real application that wiring is performed by the
 * application bootstrap code (see {@code DLogConfigNettyMethods.buildNettySender}), which creates a
 * {@code LogEventSenderNettyImpl}, publishes it via {@code DLogAppender.INSTANCE.setLogEventSender}
 * and starts the authentication handshake. The resilience tool is a standalone CLI without a config
 * layer, so somebody has to perform that same bootstrap: build the sender from the CLI parameters,
 * own its reconnection {@link Timer}, authenticate, wait for readiness and shut everything down at
 * the end of the run. This class is exactly that bootstrap step packaged as a single {@link
 * AutoCloseable} handle; it is convenience wiring, not interception.
 *
 * <p>It does not interfere with the communication between {@code DLogAppender} and the real sender:
 * every method is a pure 1:1 delegation to {@link LogEventSenderNettyImpl} with no buffering,
 * queuing, transformation or extra retry logic. Everything the resilience run exercises (appender
 * queue and discard threshold, sender thread, reconnect with capped backoff, authentication
 * handshake, channel watermarks, asynchronous write accounting) is 100% production code.
 *
 * <p>One connection owns one sender, its reconnection timer and hence one TCP connection, mirroring
 * how a real application submits log events. It is injected into {@code DLogAppender.INSTANCE},
 * which drives it from its background sender thread.
 */
public class DLogConnection
    implements LogEventSender,
        LogEventSenderConnectionStatus,
        LogEventSenderMetrics,
        AutoCloseable {
  private final LogEventSenderNettyImpl sender;
  private final Timer timer;
  private final String user;
  private final String password;

  public DLogConnection(String host, int port, String user, String password) {
    this.user = user;
    this.password = password;
    this.timer = new Timer("dlog-resilience-sender-timer", true);
    this.sender = new LogEventSenderNettyImpl(host, port, new LogEventDataIoGsonImpl(), timer);
  }

  /** Starts asynchronous connection and authentication. */
  public void connectAsync() {
    sender.connectAsync(DLogCredentialsMapper.map(new DLogCredentials(user, password)));
  }

  /**
   * Waits until the server accepted authentication and events may be sent.
   *
   * @return {@code true} if ready, {@code false} if the timeout elapsed first
   */
  public boolean awaitReady(long timeoutMillis) throws InterruptedException {
    long deadline = System.currentTimeMillis() + timeoutMillis;
    while (!sender.isCanSend() && System.currentTimeMillis() < deadline) {
      Thread.sleep(50);
    }
    return sender.isCanSend();
  }

  @Override
  public void send(LogEventData logEventData) {
    sender.send(logEventData);
  }

  @Override
  public void sendBatch(List<LogEventData> batch) {
    sender.sendBatch(batch);
  }

  @Override
  public boolean isCanSend() {
    return sender.isCanSend();
  }

  @Override
  public void setSenderReadyCallback(Runnable callback) {
    sender.setSenderReadyCallback(callback);
  }

  @Override
  public int getAvailableWriteSlots() {
    return sender.getAvailableWriteSlots();
  }

  @Override
  public int getOutstandingWrites() {
    return sender.getOutstandingWrites();
  }

  @Override
  public long getAcceptedWrites() {
    return sender.getAcceptedWrites();
  }

  @Override
  public long getAsynchronousWriteFailures() {
    return sender.getAsynchronousWriteFailures();
  }

  @Override
  public void close() {
    sender.disconnect();
    timer.cancel();
  }
}
