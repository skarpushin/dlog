package org.dlog.webapp.inbound.via_own_server.handlers;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import org.dlog.shared.dto.LogEventData;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

public class LogEventDataHandler extends ChannelInboundHandlerAdapter {
  /** Free permits required before a paused connection resumes reading. */
  static final int DEFAULT_RESUME_READING_THRESHOLD = 1_000;

  private final Logger log = LoggerFactory.getLogger(getClass());
  private final LogsPersistService logsPersistService;
  private final Executor processingExecutor;
  private final Semaphore processingPermits;
  private final int resumeReadingThreshold;

  /** Whether reads are currently paused while the persistence backlog drains. */
  private volatile boolean isReadsPaused;

  public LogEventDataHandler(
      LogsPersistService logsPersistService,
      Executor processingExecutor,
      Semaphore processingPermits) {
    this(
        logsPersistService,
        processingExecutor,
        processingPermits,
        DEFAULT_RESUME_READING_THRESHOLD);
  }

  LogEventDataHandler(
      LogsPersistService logsPersistService,
      Executor processingExecutor,
      Semaphore processingPermits,
      int resumeReadingThreshold) {
    this.logsPersistService = logsPersistService;
    this.processingExecutor = processingExecutor;
    this.processingPermits = processingPermits;
    this.resumeReadingThreshold = resumeReadingThreshold;
  }

  @Override
  public void channelRead(ChannelHandlerContext ctx, Object msg) {
    if (!processingPermits.tryAcquire()) {
      pauseReading(ctx);
      return;
    }

    try {
      processingExecutor.execute(
          () -> {
            try {
              LogEventData data = (LogEventData) msg;
              if (!StringUtils.hasText(data.getNodeIp())) {
                data.setNodeIp(getIp(ctx.channel().remoteAddress()));
              }
              logsPersistService.persist(data);
            } catch (Exception e) {
              log.warn("Persist failed from " + ctx.channel().remoteAddress(), e);
            } finally {
              processingPermits.release();
              resumeReadingIfBacklogDrained(ctx);
            }
          });
    } catch (RejectedExecutionException e) {
      processingPermits.release();
      log.warn("Persistence executor rejected a log from " + ctx.channel().remoteAddress(), e);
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
