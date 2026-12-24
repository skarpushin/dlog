package org.dlog.shared.netty;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.compression.DecompressionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class InboundExceptionHandler extends ChannelInboundHandlerAdapter {
  private final Logger log = LoggerFactory.getLogger(getClass());

  /**
   * Logs the exception with the messages of its whole cause chain on one line. A stack trace is not
   * printed: the exceptions of a channel mostly come from a peer which sends what cannot be
   * processed, and one such peer can produce them faster than a log with stack traces can be read.
   */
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
