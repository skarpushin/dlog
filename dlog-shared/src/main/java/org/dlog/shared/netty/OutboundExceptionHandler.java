package org.dlog.shared.netty;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;

public class OutboundExceptionHandler extends ChannelOutboundHandlerAdapter {

  /**
   * Prints the exception with the messages of its whole cause chain on one line. A stack trace is
   * not printed: an outbound exception mostly means that the peer cannot be reached, which fails
   * every write until it is back.
   */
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
