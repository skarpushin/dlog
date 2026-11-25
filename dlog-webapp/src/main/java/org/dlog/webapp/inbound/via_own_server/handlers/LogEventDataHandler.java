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

  /** Whether reads are currently paused while the persistence backlog drains. */
  private volatile boolean isReadsPaused;

  /**
   * Legacy constructor that dispatches each event through the given executor, preserving the
   * pre-dispatcher behavior for tests and custom integrations.
   *
   * @param logsPersistService persistence service invoked per event in the executor
   * @param processingExecutor executor used to run persistence off the event loop
   * @param processingPermits permits bounding the number of in-flight events
   */
  public LogEventDataHandler(
      LogsPersistService logsPersistService,
      Executor processingExecutor,
      Semaphore processingPermits) {
    this(
        executorDispatcher(logsPersistService, processingExecutor),
        processingPermits,
        DEFAULT_RESUME_READING_THRESHOLD);
  }

  LogEventDataHandler(
      LogsPersistService logsPersistService,
      Executor processingExecutor,
      Semaphore processingPermits,
      int resumeReadingThreshold) {
    this(
        executorDispatcher(logsPersistService, processingExecutor),
        processingPermits,
        resumeReadingThreshold);
  }

  /** Dispatcher-based constructor used by the production Netty server wiring. */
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
   * Wraps a plain executor into a dispatcher, keeping the legacy per-event execution semantics.
   *
   * @param logsPersistService persistence service invoked per event
   * @param processingExecutor executor used to run persistence off the event loop
   * @return dispatcher executing one event per executor task
   */
  private static PersistDispatcher executorDispatcher(
      LogsPersistService logsPersistService, Executor processingExecutor) {
    Logger log = LoggerFactory.getLogger(LogEventDataHandler.class);
    return new PersistDispatcher() {
      @Override
      public void dispatch(LogEventData event, Runnable onComplete) {
        try {
          processingExecutor.execute(
              () -> {
                try {
                  logsPersistService.persist(event);
                } catch (Exception e) {
                  log.warn("Persist failed", e);
                } finally {
                  onComplete.run();
                }
              });
        } catch (RejectedExecutionException e) {
          log.warn("Persistence executor rejected a log event", e);
          onComplete.run();
        }
      }

      @Override
      public void shutdown() {
        // nothing to stop: lifecycle is owned by the executor's creator
      }
    };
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
