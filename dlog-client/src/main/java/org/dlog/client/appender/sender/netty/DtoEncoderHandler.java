package org.dlog.client.appender.sender.netty;

import com.google.common.base.Preconditions;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToByteEncoder;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.io.LogEventDataIo;

public class DtoEncoderHandler extends MessageToByteEncoder<LogEventData> {
  private final LogEventDataIo logEventDataIo;

  public DtoEncoderHandler(LogEventDataIo logEventDataIo) {
    Preconditions.checkNotNull(logEventDataIo, "logEventDataIo required");
    this.logEventDataIo = logEventDataIo;
  }

  @Override
  protected void encode(ChannelHandlerContext ctx, LogEventData msg, ByteBuf out) {
    try {
      out.writeBytes(logEventDataIo.serialize(msg));
    } catch (Exception e) {
      throw new RuntimeException("Failed to de-serialize incoming message using LogEventDataIo", e);
    }
  }
}
