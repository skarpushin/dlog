package org.dlog.webapp.inbound.via_own_server.impl;

import com.google.common.base.Preconditions;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.LengthFieldBasedFrameDecoder;
import io.netty.handler.codec.LengthFieldPrepender;
import io.netty.handler.codec.compression.JdkZlibDecoder;
import io.netty.handler.codec.compression.JdkZlibEncoder;
import io.netty.handler.timeout.IdleState;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.concurrent.DefaultEventExecutorGroup;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.EventExecutorGroup;
import java.util.concurrent.Semaphore;
import org.dlog.shared.io.LogEventDataIo;
import org.dlog.shared.netty.InboundExceptionHandler;
import org.dlog.shared.netty.LogEventDataDecoderHandler;
import org.dlog.shared.netty.LogEventDataEncoderHandler;
import org.dlog.webapp.inbound.via_own_server.DLogNettyServer;
import org.dlog.webapp.inbound.via_own_server.UserAuthCheck;
import org.dlog.webapp.inbound.via_own_server.handlers.DLogAuthHandler;
import org.dlog.webapp.inbound.via_own_server.handlers.LogEventDataHandler;
import org.dlog.webapp.inbound.via_own_server.handlers.PersistDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Binds a Netty server socket on the configured port. Every inbound connection gets a pipeline that
 * decodes, authenticates and hands the received events over to a shared {@link PersistDispatcher}.
 */
public class DLogNettyServerImpl implements DLogNettyServer {
  public static final int BUFFER_SIZE = 65536;

  /**
   * Defines for how long an inbound connection may deliver no data before it is closed. Healthy
   * clients heartbeat at least every few seconds, so anything beyond a minute of silence means the
   * peer is gone without closing the connection (network black hole, crashed host) and the channel
   * must be reaped, otherwise dead channels accumulate together with their pipeline state and
   * native zlib resources.
   */
  public static final int CLIENT_INACTIVITY_TIMEOUT_SECONDS = 60;

  /**
   * Holds how many connections have their credentials verified at the same time. One verification
   * takes tens of milliseconds, so the reconnection of many clients at once takes a few seconds
   * instead of loading the CPUs of the server.
   */
  public static final int CREDENTIALS_CHECK_THREADS = 4;

  private static final Logger log = LoggerFactory.getLogger(DLogNettyServer.class);

  private final LogEventDataIo logEventDataIo;

  private final UserAuthCheck userAuthCheck;
  private final int port;

  private ChannelFuture servetChannelFuture;

  private final EventLoopGroup acceptorLoop = new NioEventLoopGroup();
  private final EventLoopGroup ioLoop = new NioEventLoopGroup();
  private final EventExecutorGroup credentialsCheckExecutor =
      new DefaultEventExecutorGroup(
          CREDENTIALS_CHECK_THREADS, new DefaultThreadFactory("dlog-ingestion-auth"));

  private final Semaphore processingPermits = new Semaphore(10_000);

  /** Receives the decoded events; its shutdown belongs to the stop of the server. */
  private final PersistDispatcher persistDispatcher;

  public DLogNettyServerImpl(
      int port,
      LogEventDataIo logEventDataIo,
      UserAuthCheck userAuthCheck,
      PersistDispatcher persistDispatcher) {
    Preconditions.checkArgument(
        port > 0 && port <= 65535, "port must be a valid TCP port: " + port);
    Preconditions.checkNotNull(logEventDataIo, "logEventDataIo required");
    Preconditions.checkNotNull(userAuthCheck, "userAuthCheck required");
    Preconditions.checkNotNull(persistDispatcher, "persistDispatcher required");
    this.port = port;
    this.userAuthCheck = userAuthCheck;
    this.logEventDataIo = logEventDataIo;
    this.persistDispatcher = persistDispatcher;
  }

  @Override
  public void start() {
    try {
      ServerBootstrap server = new ServerBootstrap();
      server
          .group(acceptorLoop, ioLoop)
          .channel(NioServerSocketChannel.class)
          .childOption(ChannelOption.SO_KEEPALIVE, true)
          .childHandler(channelInitializer);

      this.servetChannelFuture = server.bind(port).sync();
      log.info("Server listening at: {}", this.servetChannelFuture.channel().localAddress());
    } catch (Exception e) {
      throw new RuntimeException("DLogNettyServer init failed", e);
    }
  }

  @Override
  public void blockThreadUntilServerStopped() throws InterruptedException {
    servetChannelFuture.channel().closeFuture().sync();
  }

  private final ChannelInitializer<SocketChannel> channelInitializer =
      new ChannelInitializer<>() {
        @Override
        protected void initChannel(SocketChannel ch) {
          ch.pipeline()
              .addLast("idle", new IdleConnectionReaper(CLIENT_INACTIVITY_TIMEOUT_SECONDS));
          ch.pipeline().addLast("length-out", new LengthFieldPrepender(2));
          ch.pipeline().addLast("compress-out", new JdkZlibEncoder());
          ch.pipeline().addLast("serialize-out", new LogEventDataEncoderHandler(logEventDataIo));
          ch.pipeline()
              .addLast("length", new LengthFieldBasedFrameDecoder(BUFFER_SIZE, 0, 2, 0, 2));
          ch.pipeline().addLast("decompress", new JdkZlibDecoder(BUFFER_SIZE * 10));
          ch.pipeline().addLast("deserialize", new LogEventDataDecoderHandler(logEventDataIo));
          ch.pipeline()
              .addLast("auth", new DLogAuthHandler(userAuthCheck, credentialsCheckExecutor));
          ch.pipeline()
              .addLast(
                  "handleLogEvent", new LogEventDataHandler(persistDispatcher, processingPermits));
          ch.pipeline().addLast("exceptions", new InboundExceptionHandler());
        }
      };

  /**
   * Closes connections which went silent. {@link LogEventDataHandler} intentionally pauses reading
   * (autoRead off) when persisting is backpressured, so such a connection must not be reaped just
   * because it delivers no data while paused.
   */
  private static final class IdleConnectionReaper extends IdleStateHandler {
    private IdleConnectionReaper(int readerIdleSeconds) {
      super(readerIdleSeconds, 0, 0);
    }

    @Override
    protected void channelIdle(ChannelHandlerContext ctx, IdleStateEvent evt) throws Exception {
      if (evt.state() == IdleState.READER_IDLE
          && ctx.channel().config().isAutoRead()
          && ctx.channel().isActive()) {
        log.info(
            "Closing inbound connection {}: no data received within {} seconds",
            ctx.channel().remoteAddress(),
            CLIENT_INACTIVITY_TIMEOUT_SECONDS);
        ctx.close();
      }
    }
  }

  @Override
  public void stop() throws InterruptedException {
    log.info("Stopping server...");
    persistDispatcher.shutdown();
    servetChannelFuture.channel().close().sync();
    ioLoop.shutdownGracefully();
    acceptorLoop.shutdownGracefully();
    credentialsCheckExecutor.shutdownGracefully();
    ioLoop.terminationFuture().sync();
    acceptorLoop.terminationFuture().sync();
    credentialsCheckExecutor.terminationFuture().sync();
    log.info("Server stopped");
  }
}
