package org.dlog.webapp.inbound.via_own_server.handlers;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.concurrent.Semaphore;
import org.dlog.shared.dto.LogEventData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

/**
 * Feeds decoded log events to a {@link PersistDispatcher}, applying backpressure by pausing reads
 * when the persistence backlog is full.
 */
public class LogEventDataHandler extends ChannelInboundHandlerAdapter {
  /** Free permits required before a paused connection resumes reading. */
  static final int DEFAULT_RESUME_READING_THRESHOLD = 1_000;

  private final Logger log = LoggerFactory.getLogger(getClass());
  private final PersistDispatcher persistDispatcher;
  private final Semaphore processingPermits;
  private final int resumeReadingThreshold;

  /** Indicates whether reads are currently paused while the persistence backlog drains. */
  private volatile boolean isReadsPaused;

  public LogEventDataHandler(PersistDispatcher persistDispatcher, Semaphore processingPermits) {
    this(persistDispatcher, processingPermits, DEFAULT_RESUME_READING_THRESHOLD);
  }

  LogEventDataHandler(
      PersistDispatcher persistDispatcher,
      Semaphore processingPermits,
      int resumeReadingThreshold) {
    this.persistDispatcher = persistDispatcher;
    this.processingPermits = processingPermits;
    this.resumeReadingThreshold = resumeReadingThreshold;
  }

  @Override
  public void channelRead(ChannelHandlerContext ctx, Object msg) {
    if (!processingPermits.tryAcquire()) {
      pauseReading(ctx);
      return;
    }

    LogEventData data = (LogEventData) msg;
    if (!StringUtils.hasText(data.getNodeIp())) {
      data.setNodeIp(getIp(ctx.channel().remoteAddress()));
    }

    try {
      persistDispatcher.dispatch(
          data,
          () -> {
            processingPermits.release();
            resumeReadingIfBacklogDrained(ctx);
          });
    } catch (Exception e) {
      processingPermits.release();
      log.warn("Persist dispatch failed from " + ctx.channel().remoteAddress(), e);
      ctx.close();
    }
  }

  /**
   * Pauses reads on the overloaded channel instead of closing it.
   *
   * <p>Disabling auto-read leaves the channel open and lets TCP backpressure slow the client down
   * while the persistence backlog drains. The warning is written once per pause so a sustained
   * overload does not flood the log.
   *
   * @param ctx channel pipeline context
   */
  private void pauseReading(ChannelHandlerContext ctx) {
    if (isReadsPaused) {
      return;
    }
    isReadsPaused = true;
    ctx.channel().config().setAutoRead(false);
    log.warn(
        "Persistence backlog is full; pausing log connection from {} until it drains",
        ctx.channel().remoteAddress());
    resumeReadingIfBacklogDrained(ctx);
  }

  /**
   * Resumes reading once enough permits are free again after a paused backlog drain.
   *
   * <p>The check runs after every permit release, so the pause ends as soon as the persist rate
   * catches up. Re-enabling auto-read is scheduled on the channel's event loop.
   *
   * @param ctx channel pipeline context
   */
  private void resumeReadingIfBacklogDrained(ChannelHandlerContext ctx) {
    if (!isReadsPaused || processingPermits.availablePermits() < resumeReadingThreshold) {
      return;
    }
    isReadsPaused = false;
    ctx.channel().eventLoop().execute(() -> ctx.channel().config().setAutoRead(true));
  }

  public static String getIp(SocketAddress socketAddress) {
    if (socketAddress instanceof InetSocketAddress) {
      return ((InetSocketAddress) socketAddress).getAddress().getHostAddress();
    }

    return null;
  }
}
