package org.dlog.client.appender.sender.netty;

import com.google.common.base.Preconditions;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.LengthFieldBasedFrameDecoder;
import io.netty.handler.codec.LengthFieldPrepender;
import io.netty.handler.codec.compression.JdkZlibDecoder;
import io.netty.handler.codec.compression.JdkZlibEncoder;
import io.netty.handler.timeout.IdleState;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.handler.timeout.WriteTimeoutHandler;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.LogEventSenderConnectionStatus;
import org.dlog.client.appender.api.LogEventSenderMetrics;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.io.LogEventDataIo;
import org.dlog.shared.netty.DLogNettyControl;
import org.dlog.shared.netty.LogEventDataDecoderHandler;
import org.dlog.shared.netty.OutboundExceptionHandler;
import org.springframework.util.StringUtils;

/**
 * Netty-based, best-effort sender for log events.
 *
 * <p>The sender owns one Netty worker and serializes connection-state transitions with {@link
 * #connectionLock}. It reconnects with capped exponential backoff, confirms authentication before
 * reporting the connection as usable, and closes unhealthy channels after heartbeat or write
 * timeouts. Event writes are deliberately asynchronous so neither the Log4j caller nor a Netty
 * event-loop callback waits for the network.
 *
 * <p>Asynchronous acceptance is not a delivery acknowledgement. Events accepted by Netty can be
 * lost when a connection fails, and the bounded in-flight count and channel watermarks limit memory
 * use rather than provide guaranteed delivery.
 */
public class LogEventSenderNettyImpl
    implements LogEventSender, LogEventSenderConnectionStatus, LogEventSenderMetrics {
  /** Remote server host name or address. */
  private final String host;

  /** Remote server TCP port. */
  private final int port;

  /** Codec used to serialize and deserialize log event messages. */
  private final LogEventDataIo logEventDataIo;

  /** Timer used to defer connection attempts without blocking the Netty event loop. */
  private final Timer timer;

  /** Guards connection state shared by caller, timer, and Netty event-loop threads. */
  private final Object connectionLock = new Object();

  /** Whether the caller currently wants the sender to maintain a connection. */
  private volatile boolean isWantConnection = false;

  /** Currently active channel, if any; callbacks verify its generation before changing state. */
  private volatile Channel activeChannel;

  /** Connect attempt currently in progress, or {@code null} when no attempt is active. */
  private ChannelFuture connectingFuture;

  /** Delayed connection attempt currently registered with {@link #timer}. */
  private TimerTask scheduledConnect;

  /** Authentication deadline for the active channel, or {@code null} after confirmation. */
  private io.netty.util.concurrent.ScheduledFuture<?> authTimeout;

  /** Monotonically increasing identity used to ignore callbacks from stale channels. */
  private long connectionGeneration;

  /** Delay for the next retry; reset after a successful connection and capped at a maximum. */
  private long retryDelayMillis = INITIAL_RETRY_DELAY_MILLIS;

  /** Whether this sender has been permanently shut down. */
  private volatile boolean isShutdown;

  /** Netty event-loop group owned by this sender and released by {@link #disconnect()}. */
  private EventLoopGroup workerGroup;

  /** Configured Netty bootstrap reused for each connection attempt. */
  private Bootstrap bootstrap;

  /** Credentials/authentication event to send when a TCP connection is established. */
  private volatile LogEventData authPacket;

  /** Whether the active channel has received the server's authentication confirmation. */
  private volatile boolean isAuthSent;

  /** Number of event writes accepted by Netty and awaiting asynchronous completion. */
  private final AtomicInteger outstandingWrites = new AtomicInteger();

  /** Cumulative number of event writes accepted by Netty for asynchronous writing. */
  private final AtomicLong acceptedWrites = new AtomicLong();

  /** Cumulative number of event writes whose asynchronous completion reported failure. */
  private final AtomicLong asynchronousWriteFailures = new AtomicLong();

  /** Callback invoked when the sender becomes ready to accept events after being unready. */
  private final AtomicReference<Runnable> senderReadyCallback = new AtomicReference<>();

  /** Connection generation for which an asynchronous write failure was most recently logged. */
  private long writeFailureLoggedGeneration = -1;

  /** Initial delay before the first reconnect retry, in milliseconds. */
  private static final long INITIAL_RETRY_DELAY_MILLIS = 250;

  /** Maximum reconnect delay, in milliseconds, preventing retries from growing without bound. */
  private static final long MAX_RETRY_DELAY_MILLIS = 30_000;

  /** Maximum decompressed protocol frame accepted by the inbound frame decoder. */
  private static final int MAX_FRAME_LENGTH = 65536;

  /** Interval at which the idle writer sends a heartbeat ping, in seconds. */
  private static final int HEARTBEAT_INTERVAL_SECONDS = 5;

  /** Maximum interval without a pong before the channel is treated as unhealthy, in seconds. */
  private static final int HEARTBEAT_TIMEOUT_SECONDS = 15;

  /** Maximum time to wait for the server's authentication response, in seconds. */
  private static final int AUTH_TIMEOUT_SECONDS = 10;

  /** Maximum time allowed for establishing a TCP connection, in milliseconds. */
  private static final int CONNECT_TIMEOUT_MILLIS = 5_000;

  /** Maximum time allowed for an individual outbound write, in seconds. */
  private static final int WRITE_TIMEOUT_SECONDS = 10;

  /** Low write-buffer watermark at which Netty may become writable again, in bytes. */
  private static final int WRITE_BUFFER_LOW_WATER_MARK = 32 * 1024;

  /** High write-buffer watermark at which new event submissions are rejected, in bytes. */
  private static final int WRITE_BUFFER_HIGH_WATER_MARK = 128 * 1024;

  /** Maximum number of event writes retained by Netty before applying backpressure. */
  private static final int MAX_OUTSTANDING_WRITES = 1024;

  /**
   * Creates and initializes a Netty sender.
   *
   * @param host remote DLog server host name or address
   * @param port remote DLog server TCP port
   * @param logEventDataIo event codec used by the Netty pipeline
   * @param timer scheduler used for delayed reconnect attempts; its lifecycle is owned by the
   *     caller
   * @throws IllegalArgumentException if {@code host} is blank or {@code port} is not positive
   * @throws NullPointerException if the codec or timer is {@code null}
   */
  public LogEventSenderNettyImpl(
      String host, int port, LogEventDataIo logEventDataIo, Timer timer) {
    Preconditions.checkArgument(port > 0, "port required");
    Preconditions.checkArgument(StringUtils.hasText(host), "host required");
    Preconditions.checkNotNull(logEventDataIo, "logEventDataIo required");
    Preconditions.checkNotNull(timer, "timer required");

    this.host = host;
    this.port = port;
    this.logEventDataIo = logEventDataIo;
    this.timer = timer;

    setup();
  }

  /**
   * Creates the Netty worker and configures the shared channel pipeline.
   *
   * <p>The write watermarks and outstanding-write limit provide two complementary bounds: Netty
   * stops reporting the channel as writable when its transport buffer is large, while the sender
   * stops accepting events when too many completion callbacks are pending. Timeout handlers and
   * heartbeat control messages allow black-holed connections to recover instead of remaining
   * apparently connected forever.
   */
  private void setup() {
    workerGroup = new NioEventLoopGroup(1);
    bootstrap = new Bootstrap();
    bootstrap.group(workerGroup);
    bootstrap.channel(NioSocketChannel.class);
    bootstrap.option(ChannelOption.SO_KEEPALIVE, true);
    bootstrap.option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MILLIS);
    bootstrap.option(
        ChannelOption.WRITE_BUFFER_WATER_MARK,
        new WriteBufferWaterMark(WRITE_BUFFER_LOW_WATER_MARK, WRITE_BUFFER_HIGH_WATER_MARK));
    bootstrap.handler(
        new ChannelInitializer<SocketChannel>() {
          /**
           * Installs codecs, timeout handlers, and control handlers for a newly opened channel.
           *
           * <p>The order is significant: outbound events are encoded and compressed before the
           * length prefix is written, while inbound frames are bounded, decompressed, decoded, and
           * then offered to the control handler. The exception handler is last so failures not
           * handled by an earlier component close the channel and trigger recovery.
           *
           * @param ch channel being initialized
           */
          @Override
          public void initChannel(SocketChannel ch) {
            try {
              ch.pipeline().addLast(new OutboundExceptionHandler());
              ch.pipeline().addLast(new LengthFieldPrepender(2));
              ch.pipeline().addLast(new JdkZlibEncoder());
              ch.pipeline().addLast(new DtoEncoderHandler(logEventDataIo));
              ch.pipeline().addLast(new LengthFieldBasedFrameDecoder(MAX_FRAME_LENGTH, 0, 2, 0, 2));
              ch.pipeline().addLast(new JdkZlibDecoder(MAX_FRAME_LENGTH * 10));
              ch.pipeline().addLast(new LogEventDataDecoderHandler(logEventDataIo));
              ch.pipeline().addLast(new IdleStateHandler(0, HEARTBEAT_INTERVAL_SECONDS, 0));
              ch.pipeline().addLast(new WriteTimeoutHandler(WRITE_TIMEOUT_SECONDS));
              ch.pipeline().addLast(new ClientControlHandler());
              ch.pipeline().addLast(new ClientExceptionHandler());
            } catch (Exception e) {
              logError("init channel failed", e);
              throw new RuntimeException("initChannel failed", e);
            }
          }
        });
  }

  /**
   * Requests that the sender establish and maintain an authenticated connection.
   *
   * <p>The request is idempotent: an active connection, in-flight attempt, or scheduled retry is
   * reused rather than duplicated. The authentication packet is replaced so a later attempt uses
   * the latest credentials.
   *
   * @param authPacket authentication event sent after TCP connection establishment
   * @throws IllegalStateException if this sender has already been shut down
   * @throws NullPointerException if {@code authPacket} is {@code null}
   */
  public void connectAsync(LogEventData authPacket) {
    Preconditions.checkNotNull(authPacket, "authPacket required");
    synchronized (connectionLock) {
      Preconditions.checkState(!isShutdown, "Sender is shut down");
      this.authPacket = authPacket;
      isWantConnection = true;
      boolean hasActiveChannel = activeChannel != null && activeChannel.isActive();
      if (hasActiveChannel || connectingFuture != null || scheduledConnect != null) {
        logDebug(
            "connectAsync: skipped: activeChannel = "
                + isNullToString(activeChannel)
                + ", activeChannel.isActive() = "
                + hasActiveChannel
                + ", connectingFuture = "
                + isNullToString(connectingFuture)
                + ", scheduledConnect = "
                + isNullToString(scheduledConnect));
        return;
      }
      logDebug("connectAsync: Connecting to DLog server...");
      scheduleConnectLocked(10);
    }
  }

  /**
   * Produces a compact value for connection-state diagnostics without logging object contents.
   *
   * @param obj value whose nullness should be reported
   * @return {@code "null"} or {@code "not-null"}
   */
  private String isNullToString(Object obj) {
    return obj == null ? "null" : "not-null";
  }

  /**
   * Schedules one connection attempt while the connection lock is held.
   *
   * <p>Keeping the timer task reference makes retries cancellable and prevents duplicate delayed
   * attempts. The task only transfers control to {@link #doConnect()}; it does not perform Netty
   * work on the timer thread.
   *
   * @param delayMillis delay before attempting to connect
   */
  private void scheduleConnectLocked(long delayMillis) {
    if (!isWantConnection || isShutdown || connectingFuture != null || scheduledConnect != null) {
      logDebug(
          "scheduleConnectLocked: skipped: isWantConnection = "
              + isWantConnection
              + ", isShutdown = "
              + isShutdown
              + ", connectingFuture = "
              + isNullToString(connectingFuture)
              + ", scheduledConnect = "
              + isNullToString(scheduledConnect));
      return;
    }
    TimerTask task =
        new TimerTask() {
          /** Starts the deferred connection attempt after clearing its scheduled marker. */
          @Override
          public void run() {
            synchronized (connectionLock) {
              if (scheduledConnect == this) {
                scheduledConnect = null;
              }
            }
            doConnect();
          }
        };
    scheduledConnect = task;
    timer.schedule(task, delayMillis);
  }

  /**
   * Starts a single asynchronous Netty connection attempt.
   *
   * <p>All completion paths clear their own in-flight marker. A failed attempt closes its channel
   * and schedules a backoff retry; a successful attempt is accepted only if no newer active channel
   * or shutdown request appeared in the meantime.
   */
  private void doConnect() {
    ChannelFuture f = null;
    try {
      synchronized (connectionLock) {
        if (!isWantConnection || isShutdown || connectingFuture != null) {
          logDebug(
              "doConnect: skipped. isWantConnection = "
                  + isWantConnection
                  + ", isShutdown = "
                  + isShutdown
                  + ", connectingFuture = "
                  + isNullToString(connectingFuture));
          return;
        }
        isAuthSent = false;
        f = bootstrap.connect(host, port);
        connectingFuture = f;
      }
      f.addListener(
          new ChannelFutureListener() {
            /**
             * Handles the result of the asynchronous connect operation.
             *
             * <p>Failure schedules recovery. Success installs the channel only when this attempt is
             * still current, then starts authentication and close detection.
             *
             * @param future completed connect future
             */
            @Override
            public void operationComplete(ChannelFuture future) {
              synchronized (connectionLock) {
                if (connectingFuture == future) {
                  connectingFuture = null;
                }
              }
              if (!future.isSuccess()) {
                logError("Connection failed", future.cause());
                future.channel().close();
                scheduleRetry();
                return;
              }

              Channel channel = future.channel();
              long generation;
              synchronized (connectionLock) {
                if (!isWantConnection || isShutdown || activeChannel != null) {
                  logDebug(
                      "doConnect::operationComplete: skipped: isWantConnection = "
                          + isWantConnection
                          + ", isShutdown = "
                          + isShutdown
                          + ", activeChannel = "
                          + isNullToString(activeChannel));
                  channel.close();
                  return;
                }
                activeChannel = channel;
                generation = ++connectionGeneration;
                retryDelayMillis = INITIAL_RETRY_DELAY_MILLIS;
              }
              connectionEstablished(channel, generation);
              addCloseDetectListener(channel, generation);
            }

            /**
             * Registers a generation-aware callback for channel closure.
             *
             * @param channel channel whose closure is being observed
             * @param generation identity assigned to that channel
             */
            private void addCloseDetectListener(Channel channel, long generation) {
              // if the channel connection is lost, the ChannelFutureListener.operationComplete()
              // will be called
              channel
                  .closeFuture()
                  .addListener(
                      (ChannelFutureListener) future -> connectionLost(channel, generation));
            }
          });
    } catch (Exception ex) {
      logError("Connection exception", ex);
      synchronized (connectionLock) {
        if (connectingFuture == f) {
          connectingFuture = null;
        }
      }
      scheduleRetry();
    }
  }

  /**
   * Schedules the next reconnect using capped exponential backoff.
   *
   * <p>The lock and scheduled-task check make repeated failure notifications harmless: at most one
   * retry is pending. A successful connection resets the delay in the connect completion path.
   */
  private void scheduleRetry() {
    synchronized (connectionLock) {
      if (!isWantConnection || isShutdown || connectingFuture != null || scheduledConnect != null) {
        logDebug(
            "scheduleRetry: skipped: isWantConnection = "
                + isWantConnection
                + ", isShutdown = "
                + isShutdown
                + ", connectingFuture = "
                + isNullToString(connectingFuture)
                + ", scheduledConnect = "
                + isNullToString(scheduledConnect));
        return;
      }
      long delay = retryDelayMillis;
      retryDelayMillis = Math.min(MAX_RETRY_DELAY_MILLIS, retryDelayMillis * 2);
      scheduleConnectLocked(delay);
    }
  }

  /**
   * Clears state for a closed active channel and requests recovery.
   *
   * <p>Callbacks from stale channels are ignored. This prevents an old close notification from
   * clearing a newer healthy channel or creating an extra reconnect attempt.
   *
   * @param channel channel reported as closed
   * @param generation generation captured when the channel became active
   */
  private void connectionLost(Channel channel, long generation) {
    synchronized (connectionLock) {
      if (activeChannel != channel || connectionGeneration != generation) {
        return;
      }
      activeChannel = null;
      isAuthSent = false;
      if (authTimeout != null) {
        authTimeout.cancel(false);
        authTimeout = null;
      }
    }
    logDebug("Connection lost");
    scheduleRetry();
  }

  /**
   * Sends authentication on a newly established channel and starts its response deadline.
   *
   * <p>The channel is not considered connected until an AUTH_OK control message arrives. A local
   * write completion only proves that Netty accepted the authentication bytes, so it cannot be used
   * as proof that credentials were accepted by the server.
   *
   * @param channel newly established channel
   * @param generation generation assigned to the channel
   */
  private void connectionEstablished(Channel channel, long generation) {
    logDebug("Connection established");
    ChannelFuture authWrite;
    try {
      authWrite = channel.writeAndFlush(authPacket);
    } catch (Exception e) {
      logError("Failed to send auth packet", e);
      channel.close();
      connectionLost(channel, generation);
      return;
    }
    authWrite.addListener(
        future -> {
          if (!future.isSuccess()) {
            logError("Failed to send auth packet", future.cause());
            channel.close();
            connectionLost(channel, generation);
            return;
          }
          logDebug("Auth packet sent");
          synchronized (connectionLock) {
            if (activeChannel == channel
                && connectionGeneration == generation
                && channel.isActive()
                && !isAuthSent) {
              authTimeout =
                  channel
                      .eventLoop()
                      .schedule(
                          () -> authenticationTimedOut(channel, generation),
                          AUTH_TIMEOUT_SECONDS,
                          TimeUnit.SECONDS);
            }
          }
        });
  }

  /**
   * Closes a channel that did not confirm authentication before its deadline.
   *
   * @param channel channel awaiting authentication
   * @param generation generation captured when authentication started
   */
  private void authenticationTimedOut(Channel channel, long generation) {
    synchronized (connectionLock) {
      if (activeChannel != channel || connectionGeneration != generation || isAuthSent) {
        return;
      }
    }
    logError("Authentication response timed out", new IllegalStateException("No auth response"));
    channel.close();
  }

  /**
   * Marks a channel ready after the server confirms its credentials.
   *
   * @param channel channel that received AUTH_OK
   */
  private void authenticationConfirmed(Channel channel) {
    synchronized (connectionLock) {
      if (activeChannel != channel || !channel.isActive()) {
        return;
      }
      isAuthSent = true;
      if (authTimeout != null) {
        authTimeout.cancel(false);
        authTimeout = null;
      }
    }
    logDebug("Authentication confirmed");
    notifySenderReady();
  }

  /**
   * Permanently stops reconnecting after the server rejects the credentials.
   *
   * <p>Unlike a transient network failure, authentication rejection is not retried automatically;
   * this avoids a tight reconnect loop until the caller supplies new credentials and explicitly
   * requests a connection.
   *
   * @param channel channel that received AUTH_FAILED
   */
  private void authenticationFailed(Channel channel) {
    synchronized (connectionLock) {
      if (activeChannel != channel) {
        return;
      }
      isWantConnection = false;
      isAuthSent = false;
      if (authTimeout != null) {
        authTimeout.cancel(false);
        authTimeout = null;
      }
    }
    logError("Authentication rejected", new IllegalStateException("Server rejected credentials"));
    channel.close();
  }

  /** Handles authentication and heartbeat control messages on the active channel. */
  private final class ClientControlHandler extends SimpleChannelInboundHandler<LogEventData> {
    /** Monotonic time of the most recent pong, used to detect a black-holed connection. */
    private long lastPongNanos = System.nanoTime();

    /**
     * Processes control messages and ignores other decoded messages.
     *
     * <p>AUTH_OK changes the externally visible connection state only after the server confirms
     * credentials. PING is answered immediately, while PONG refreshes the heartbeat deadline.
     *
     * @param ctx channel pipeline context
     * @param msg decoded control message
     */
    @Override
    protected void channelRead0(ChannelHandlerContext ctx, LogEventData msg) {
      if (DLogNettyControl.is(msg, DLogNettyControl.AUTH_OK)) {
        authenticationConfirmed(ctx.channel());
      } else if (DLogNettyControl.is(msg, DLogNettyControl.AUTH_FAILED)) {
        authenticationFailed(ctx.channel());
      } else if (DLogNettyControl.is(msg, DLogNettyControl.PING)) {
        ctx.writeAndFlush(DLogNettyControl.message(DLogNettyControl.PONG));
      } else if (DLogNettyControl.is(msg, DLogNettyControl.PONG)) {
        lastPongNanos = System.nanoTime();
      }
    }

    /**
     * Signals readiness when the channel becomes writable again.
     *
     * <p>When the outbound buffer drops below the low watermark, callers that suspended submission
     * because {@code isCanSend()} returned {@code false} can resume immediately.
     *
     * @param ctx channel pipeline context
     * @throws Exception if the pipeline cannot propagate the writability change
     */
    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) throws Exception {
      if (ctx.channel().isWritable()) {
        notifySenderReady();
      }
      super.channelWritabilityChanged(ctx);
    }

    /**
     * Sends a heartbeat ping when the writer has been idle, or closes the channel after a missed
     * pong deadline.
     *
     * @param ctx channel pipeline context
     * @param evt pipeline user event, normally an {@link IdleStateEvent}
     * @throws Exception if an unrelated pipeline user event cannot be propagated
     */
    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
      if (evt instanceof IdleStateEvent idleEvent
          && idleEvent.state() == IdleState.WRITER_IDLE
          && isCanSend()) {
        if (System.nanoTime() - lastPongNanos
            > TimeUnit.SECONDS.toNanos(HEARTBEAT_TIMEOUT_SECONDS)) {
          logError("Heartbeat response timed out", new IllegalStateException("No pong response"));
          ctx.close();
        } else {
          ctx.writeAndFlush(DLogNettyControl.message(DLogNettyControl.PING));
        }
      } else {
        super.userEventTriggered(ctx, evt);
      }
    }
  }

  /** Converts uncaught pipeline failures into channel closure and reconnect recovery. */
  private final class ClientExceptionHandler extends ChannelInboundHandlerAdapter {
    /**
     * Logs an inbound pipeline failure and closes the affected channel.
     *
     * @param ctx channel pipeline context
     * @param cause failure raised by the pipeline
     */
    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
      logError("Netty channel failure", cause);
      ctx.close();
    }
  }

  /**
   * Stops reconnecting, closes active or in-progress channels, and shuts down the Netty worker.
   *
   * <p>The operation is safe before the first connection, while connecting, and after a channel has
   * already closed. It does not close the caller-owned {@link #timer}; the caller remains
   * responsible for that scheduler's lifecycle.
   */
  public void disconnect() {
    Channel channel;
    ChannelFuture future;
    synchronized (connectionLock) {
      isWantConnection = false;
      isShutdown = true;
      if (scheduledConnect != null) {
        scheduledConnect.cancel();
        scheduledConnect = null;
      }
      channel = activeChannel;
      future = connectingFuture;
      connectingFuture = null;
      activeChannel = null;
      isAuthSent = false;
      if (authTimeout != null) {
        authTimeout.cancel(false);
        authTimeout = null;
      }
    }
    if (future != null) {
      future.channel().close();
    }
    if (channel != null) {
      channel.close();
    }
    workerGroup.shutdownGracefully();
  }

  /**
   * Reports whether an authenticated, active, and currently writable channel is available.
   *
   * <p>Writability is included because a channel whose outbound buffer is above its high watermark
   * cannot safely accept more events without allowing unbounded memory growth. The in-flight write
   * bound is included for the same reason: it keeps this readiness signal consistent with the guard
   * enforced by {@link #send(LogEventData)} so callers can avoid rejected writes. This is a local
   * health signal, not proof that the remote server has received or persisted an event.
   *
   * @return {@code true} when the sender may accept an event write
   */
  @Override
  public boolean isCanSend() {
    if (!isAuthSent) {
      return false;
    }

    Channel channel = activeChannel;
    return channel != null
        && channel.isActive()
        && channel.isWritable()
        && outstandingWrites.get() < MAX_OUTSTANDING_WRITES;
  }

  /**
   * Reports how many additional events the in-flight write bound can still absorb.
   *
   * <p>The estimate mirrors the guard enforced by {@link #send(LogEventData)} and {@link
   * #sendBatch(List)}: it is the remaining distance to {@code MAX_OUTSTANDING_WRITES} while the
   * sender is ready, and zero whenever {@code isCanSend()} is {@code false}. The value is advisory
   * only - concurrent write completions free slots while it is being read - so callers must still
   * treat a rejected submission as best effort.
   *
   * @return remaining in-flight slots, or {@code 0} when the sender cannot accept writes
   */
  @Override
  public int getAvailableWriteSlots() {
    return isCanSend() ? MAX_OUTSTANDING_WRITES - outstandingWrites.get() : 0;
  }

  /**
   * Submits one event for bounded asynchronous writing on the active Netty channel.
   *
   * <p>The connection lock reserves an in-flight slot together with the channel generation before
   * writing. This prevents concurrent callers from exceeding the bound and lets completion
   * callbacks identify stale channels. A failed submission releases the reservation immediately; a
   * later asynchronous failure releases it in the completion callback.
   *
   * <p>The method deliberately returns before network delivery completes. The caller must treat a
   * normal return as local acceptance only; a disconnect can still lose the event, and the sender
   * does not replay it or provide a persistence acknowledgement.
   *
   * @param logEventData event to encode and write
   * @throws IllegalStateException if the sender is unauthenticated, disconnected, unwritable, or
   *     already at the in-flight write limit
   * @throws RuntimeException if Netty rejects the write synchronously
   */
  @Override
  public void send(LogEventData logEventData) {
    Channel channel;
    long generation;
    boolean writeReserved = false;
    try {
      synchronized (connectionLock) {
        Preconditions.checkState(isAuthSent, "Cannot send, not authenticated");
        channel = activeChannel;
        Preconditions.checkState(
            channel != null && channel.isActive(), "Cannot send, not connected");
        Preconditions.checkState(channel.isWritable(), "Cannot send, channel is not writable");
        Preconditions.checkState(
            outstandingWrites.get() < MAX_OUTSTANDING_WRITES,
            "Cannot send, too many writes are outstanding");
        outstandingWrites.incrementAndGet();
        writeReserved = true;
        generation = connectionGeneration;
      }
      ChannelFuture writeFuture = channel.writeAndFlush(logEventData);
      writeFuture.addListener(future -> writeCompleted(channel, generation, future));
      acceptedWrites.incrementAndGet();
    } catch (Exception e) {
      if (writeReserved) {
        outstandingWrites.decrementAndGet();
      }
      throw new RuntimeException("Send failed", e);
    }
  }

  /**
   * Registers a callback invoked when the sender becomes ready to accept events again.
   *
   * <p>The callback is signaled from the Netty event loop when the channel becomes writable, when
   * authentication is confirmed, and when an asynchronous write completes, so a caller that waited
   * on {@link #isCanSend()} can resume promptly instead of polling on a fixed timer.
   *
   * @param callback action to run when the sender becomes ready, or {@code null} to clear
   */
  @Override
  public void setSenderReadyCallback(Runnable callback) {
    senderReadyCallback.set(callback);
  }

  /**
   * Runs the readiness callback if one is registered.
   *
   * <p>Signaling when nothing waits on readiness is harmless and keeps call sites simple.
   */
  private void notifySenderReady() {
    Runnable callback = senderReadyCallback.get();
    if (callback != null) {
      callback.run();
    }
  }

  /**
   * Submits a batch of events with one connection-lock acquisition and a single flush.
   *
   * <p>The connection lock reserves an in-flight slot per event together with the channel
   * generation before any write, which keeps the same in-flight bound guarantee as {@link
   * #send(LogEventData)} while paying the lock and validation cost once per batch. Events are then
   * written to the pipeline without flushing and the channel is flushed once, so the whole batch
   * costs one flush instead of one flush per event. Per-event completion listeners preserve the
   * existing asynchronous-failure accounting.
   *
   * <p>Like {@link #send(LogEventData)}, a normal return is local acceptance only. If the method
   * throws, some events may already have been written to the pipeline; callers treat the outcome as
   * best effort and requeue at their own discretion.
   *
   * @param batch events to encode and write in one submission
   * @throws IllegalStateException if the sender is unauthenticated, disconnected, unwritable, or
   *     would exceed the in-flight write limit with this batch
   * @throws RuntimeException if Netty rejects a write synchronously
   */
  @Override
  public void sendBatch(List<LogEventData> batch) {
    if (batch.isEmpty()) {
      return;
    }

    Channel channel;
    long generation;
    int reserved;
    synchronized (connectionLock) {
      Preconditions.checkState(isAuthSent, "Cannot send, not authenticated");
      channel = activeChannel;
      Preconditions.checkState(channel != null && channel.isActive(), "Cannot send, not connected");
      Preconditions.checkState(channel.isWritable(), "Cannot send, channel is not writable");
      Preconditions.checkState(
          outstandingWrites.get() + batch.size() <= MAX_OUTSTANDING_WRITES,
          "Cannot send, too many writes are outstanding");
      outstandingWrites.addAndGet(batch.size());
      reserved = batch.size();
      generation = connectionGeneration;
    }

    int written = 0;
    try {
      for (LogEventData logEventData : batch) {
        ChannelFuture writeFuture = channel.write(logEventData);
        writeFuture.addListener(future -> writeCompleted(channel, generation, future));
        acceptedWrites.incrementAndGet();
        written++;
      }
      channel.flush();
    } catch (Exception e) {
      // Writes already issued have their own completion listeners; only slots without a write
      // release their reservation here.
      int orphanReservations = reserved - written;
      if (orphanReservations > 0) {
        outstandingWrites.addAndGet(-orphanReservations);
      }
      throw new RuntimeException("Send failed", e);
    }
  }

  /**
   * Completes accounting for an asynchronous event write and recovers from write failure.
   *
   * <p>Failures are counted and logged once per connection generation to preserve observability
   * without flooding stderr when many queued writes fail together. Closing the failed channel
   * causes the normal generation-aware reconnect path to run.
   *
   * @param channel channel that owned the write
   * @param generation channel generation captured when the write was accepted
   * @param future completed Netty write future
   */
  private void writeCompleted(
      Channel channel, long generation, io.netty.util.concurrent.Future<?> future) {
    outstandingWrites.decrementAndGet();
    if (future.isSuccess()) {
      // A completed write freed capacity or unblocked the channel buffer; wake a caller that is
      // waiting for the sender to become ready instead of letting it poll until its timeout.
      notifySenderReady();
    } else {
      asynchronousWriteFailures.incrementAndGet();
      boolean logFailure;
      synchronized (connectionLock) {
        logFailure = writeFailureLoggedGeneration != generation;
        if (logFailure) {
          writeFailureLoggedGeneration = generation;
        }
      }
      if (logFailure) {
        logError("Asynchronous log event write failed", future.cause());
      }
      channel.close();
      connectionLost(channel, generation);
    }
  }

  /**
   * Returns the number of event writes awaiting Netty completion.
   *
   * @return current outstanding asynchronous write count
   */
  public int getOutstandingWrites() {
    return outstandingWrites.get();
  }

  /**
   * Returns the cumulative number of event writes accepted for asynchronous writing.
   *
   * <p>Acceptance is a local Netty result, not a remote receipt or persistence confirmation.
   *
   * @return cumulative accepted-write count
   */
  public long getAcceptedWrites() {
    return acceptedWrites.get();
  }

  /**
   * Returns the cumulative number of asynchronously completed event writes that failed.
   *
   * @return cumulative asynchronous write-failure count
   */
  public long getAsynchronousWriteFailures() {
    return asynchronousWriteFailures.get();
  }

  /**
   * Reports a sender error without using the logging framework.
   *
   * <p>This sender is itself used by the logging appender; routing diagnostics through that same
   * logging path could recursively submit the diagnostic as another log event.
   *
   * @param message short description of the failure
   * @param e optional underlying cause
   */
  private void logError(String message, Throwable e) {
    System.err.println("DLog: " + message);
    if (e != null) {
      e.printStackTrace(System.err);
    }
  }

  /**
   * Reports sender diagnostics directly to standard output.
   *
   * <p>Using the application logger here could recursively invoke this sender because it is part of
   * the logging path.
   *
   * @param message diagnostic message
   */
  private void logDebug(String message) {
    System.out.println("DLog: " + message);
  }
}
