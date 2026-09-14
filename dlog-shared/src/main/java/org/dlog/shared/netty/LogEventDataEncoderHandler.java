package org.dlog.shared.netty;

import com.google.common.base.Preconditions;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToByteEncoder;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.io.LogEventDataIo;

public class LogEventDataEncoderHandler extends MessageToByteEncoder<LogEventData> {
  private final LogEventDataIo logEventDataIo;

  public LogEventDataEncoderHandler(LogEventDataIo logEventDataIo) {
    Preconditions.checkNotNull(logEventDataIo, "logEventDataIo required");
    this.logEventDataIo = logEventDataIo;
  }

  @Override
  protected void encode(ChannelHandlerContext ctx, LogEventData msg, ByteBuf out) {
    out.writeBytes(logEventDataIo.serialize(msg));
  }
}
