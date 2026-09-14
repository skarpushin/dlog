package org.dlog.shared.netty;

import com.google.common.base.Preconditions;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import java.util.List;
import org.dlog.shared.io.LogEventDataIo;

public class LogEventDataDecoderHandler extends ByteToMessageDecoder {
  private final LogEventDataIo logEventDataIo;

  public LogEventDataDecoderHandler(LogEventDataIo logEventDataIo) {
    Preconditions.checkNotNull(logEventDataIo, "logEventDataIo required");
    this.logEventDataIo = logEventDataIo;
  }

  @Override
  protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
    byte[] bytes = new byte[in.readableBytes()];
    in.readBytes(bytes);
    out.add(logEventDataIo.deserialize(bytes));
  }
}
