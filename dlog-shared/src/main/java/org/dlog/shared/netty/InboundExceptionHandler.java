package org.dlog.shared.netty;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.compression.DecompressionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class InboundExceptionHandler extends ChannelInboundHandlerAdapter {
  private final Logger log = LoggerFactory.getLogger(getClass());

  @Override
  public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
    log.warn(
        "Got {}. Messages: {}",
        cause.getClass().getSimpleName(),
        ExceptionUtils.getAllMessagesRaw(cause));

    if (cause instanceof DecompressionException) {
      // Application can no longer process from this channel anyways. So we trigger reconnect and
      // re-init
      ctx.close();
    }
  }
}
