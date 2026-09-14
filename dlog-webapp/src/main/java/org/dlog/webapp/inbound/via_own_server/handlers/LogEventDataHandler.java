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
  private final Logger log = LoggerFactory.getLogger(getClass());
  private final LogsPersistService logsPersistService;
  private final Executor processingExecutor;
  private final Semaphore processingPermits;

  public LogEventDataHandler(
      LogsPersistService logsPersistService,
      Executor processingExecutor,
      Semaphore processingPermits) {
    this.logsPersistService = logsPersistService;
    this.processingExecutor = processingExecutor;
    this.processingPermits = processingPermits;
  }

  @Override
  public void channelRead(ChannelHandlerContext ctx, Object msg) {
    if (!processingPermits.tryAcquire()) {
      log.warn("Closing overloaded log connection from {}", ctx.channel().remoteAddress());
      ctx.close();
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
            }
          });
    } catch (RejectedExecutionException e) {
      processingPermits.release();
      log.warn("Persistence executor rejected a log from " + ctx.channel().remoteAddress(), e);
      ctx.close();
    }
  }

  public static String getIp(SocketAddress socketAddress) {
    if (socketAddress instanceof InetSocketAddress) {
      return ((InetSocketAddress) socketAddress).getAddress().getHostAddress();
    }

    return null;
  }
}
