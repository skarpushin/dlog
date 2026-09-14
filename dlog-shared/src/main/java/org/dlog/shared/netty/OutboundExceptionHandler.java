package org.dlog.shared.netty;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;

public class OutboundExceptionHandler extends ChannelOutboundHandlerAdapter {
  @SuppressWarnings("deprecation")
  @Override
  public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
    System.err.println(
        "Got "
            + cause.getClass().getSimpleName()
            + ". Messages: "
            + ExceptionUtils.getAllMessagesRaw(cause));
  }
}
