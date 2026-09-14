package org.dlog.webapp.inbound.via_own_server.handlers;

import com.google.common.base.Preconditions;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import java.util.List;
import org.dlog.shared.io.LogEventDataIo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.summerb.utils.exceptions.ExceptionUtils;

public class DtoDecoderHandler extends ByteToMessageDecoder {
  private final Logger log = LoggerFactory.getLogger(getClass());

  private final LogEventDataIo logEventDataIo;

  public DtoDecoderHandler(LogEventDataIo logEventDataIo) {
    Preconditions.checkNotNull(logEventDataIo, "logEventDataIo required");
    this.logEventDataIo = logEventDataIo;
  }

  @Override
  protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
    try {
      byte[] bytes = new byte[in.readableBytes()];
      in.readBytes(bytes);
      out.add(logEventDataIo.deserialize(bytes));
    } catch (Exception e) {
      log.warn("Message decode failed: " + ExceptionUtils.getAllMessagesRaw(e));
    }
  }
}
