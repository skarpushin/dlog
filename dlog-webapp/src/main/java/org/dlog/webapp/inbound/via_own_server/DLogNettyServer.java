package org.dlog.webapp.inbound.via_own_server;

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
import java.util.concurrent.Semaphore;
import org.dlog.shared.io.LogEventDataIo;
import org.dlog.shared.netty.InboundExceptionHandler;
import org.dlog.shared.netty.LogEventDataDecoderHandler;
import org.dlog.shared.netty.LogEventDataEncoderHandler;
import org.dlog.webapp.inbound.via_own_server.dto.DLogNettyServerBindingConfig;
import org.dlog.webapp.inbound.via_own_server.handlers.DLogAuthHandler;
import org.dlog.webapp.inbound.via_own_server.handlers.LogEventDataHandler;
import org.dlog.webapp.inbound.via_own_server.handlers.ShardedPersistDispatcher;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class DLogNettyServer {
  public static final int BUFFER_SIZE = 65536;

  /**
   * Close inbound connections which deliver no data for this long. Healthy clients heartbeat at
   * least every few seconds, so anything beyond a minute of silence means the peer is gone without
   * closing the connection (network black hole, crashed host) and it must be reaped, otherwise dead
   * channels accumulate together with their pipeline state and native zlib resources
   */
  public static final int CLIENT_INACTIVITY_TIMEOUT_SECONDS = 60;

  private static final Logger log = LoggerFactory.getLogger(DLogNettyServer.class);

  private final LogEventDataIo logEventDataIo;

  private final IpWhitelistCheck ipWhitelistCheck;
  private final UserAuthCheck userAuthCheck;
  private final LogsPersistService logsPersistService;
  private final DLogNettyServerBindingConfig serverBindingConfig;

  private ChannelFuture servetChannelFuture;

  private final EventLoopGroup acceptorLoop = new NioEventLoopGroup();
  private final EventLoopGroup ioLoop = new NioEventLoopGroup();

  private final Semaphore processingPermits = new Semaphore(10_000);

  /** Sharded, batch-draining dispatch of decoded events to the persistence service. */
  private final ShardedPersistDispatcher persistDispatcher;

  public DLogNettyServer(
      DLogNettyServerBindingConfig serverBindingConfig,
      LogEventDataIo logEventDataIo,
      IpWhitelistCheck ipWhitelistCheck,
      UserAuthCheck userAuthCheck,
      LogsPersistService logsPersistService) {
    this(
        serverBindingConfig,
        logEventDataIo,
        ipWhitelistCheck,
        userAuthCheck,
        logsPersistService,
        ShardedPersistDispatcher.DEFAULT_SHARDS,
        ShardedPersistDispatcher.DEFAULT_MAX_BATCH);
  }

  public DLogNettyServer(
      DLogNettyServerBindingConfig serverBindingConfig,
      LogEventDataIo logEventDataIo,
      IpWhitelistCheck ipWhitelistCheck,
      UserAuthCheck userAuthCheck,
      LogsPersistService logsPersistService,
      int persistShards,
      int persistMaxBatch) {
    Preconditions.checkNotNull(serverBindingConfig, "serverBindingConfig required");
    Preconditions.checkNotNull(logEventDataIo, "logEventDataIo required");
    Preconditions.checkNotNull(ipWhitelistCheck, "ipWhitelistCheck required");
    Preconditions.checkNotNull(userAuthCheck, "userAuthCheck required");
    Preconditions.checkNotNull(logsPersistService, "logsPersistService required");
    this.ipWhitelistCheck = ipWhitelistCheck;
    this.serverBindingConfig = serverBindingConfig;
    this.logsPersistService = logsPersistService;
    this.userAuthCheck = userAuthCheck;
    this.logEventDataIo = logEventDataIo;
    this.persistDispatcher =
        new ShardedPersistDispatcher(logsPersistService, persistShards, persistMaxBatch);
  }

  public void start() {
    try {
      ServerBootstrap server = new ServerBootstrap();
      server
          .group(acceptorLoop, ioLoop)
          .channel(NioServerSocketChannel.class)
          .childOption(ChannelOption.SO_KEEPALIVE, true)
          .childHandler(channelInitializer);

      this.servetChannelFuture = server.bind(serverBindingConfig.getPort()).sync();
      log.info("Server listening at: {}", this.servetChannelFuture.channel().localAddress());
    } catch (Exception e) {
      throw new RuntimeException("DLogNettyServer init failed", e);
    }
  }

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
          ch.pipeline().addLast("auth", new DLogAuthHandler(ipWhitelistCheck, userAuthCheck));
          ch.pipeline()
              .addLast(
                  "handleLogEvent", new LogEventDataHandler(persistDispatcher, processingPermits));
          ch.pipeline().addLast("exceptions", new InboundExceptionHandler());
        }
      };

  /**
   * Closes connections which went silent. Note: {@link LogEventDataHandler} intentionally pauses
   * reading (autoRead off) when persisting is backpressured - such a connection must not be reaped
   * just because it delivers no data while paused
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

  public void stop() throws InterruptedException {
    log.info("Stopping server...");
    persistDispatcher.shutdown();
    servetChannelFuture.channel().close().sync();
    ioLoop.shutdownGracefully();
    acceptorLoop.shutdownGracefully();
    ioLoop.terminationFuture().sync();
    acceptorLoop.terminationFuture().sync();
    log.info("Server stopped");
  }
}
