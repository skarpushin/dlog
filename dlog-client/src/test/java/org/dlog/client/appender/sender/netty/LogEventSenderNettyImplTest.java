package org.dlog.client.appender.sender.netty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Timer;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.io.LogEventDataIoGsonImpl;
import org.junit.jupiter.api.Test;

class LogEventSenderNettyImplTest {

  @Test
  void disconnectBeforeConnectionAttemptIsSafe() {
    LogEventSenderNettyImpl sender =
        new LogEventSenderNettyImpl("localhost", 1, new LogEventDataIoGsonImpl(), new Timer(true));

    sender.connectAsync(new LogEventData());
    sender.disconnect();

    assertFalse(sender.isCanSend());
  }

  @Test
  void configuresWriteBufferWatermark() throws Exception {
    LogEventSenderNettyImpl sender = newSender();

    try {
      Bootstrap bootstrap = (Bootstrap) readBootstrap(sender);
      WriteBufferWaterMark watermark =
          (WriteBufferWaterMark)
              bootstrap
                  .config()
                  .options()
                  .get(io.netty.channel.ChannelOption.WRITE_BUFFER_WATER_MARK);

      assertNotNull(watermark);
      assertEquals(32 * 1024, watermark.low());
      assertEquals(128 * 1024, watermark.high());
    } finally {
      sender.disconnect();
    }
  }

  @Test
  void rejectsSendWhenChannelIsUnwritable() throws Exception {
    LogEventSenderNettyImpl sender = newSender();
    EmbeddedChannel channel = new EmbeddedChannel();
    channel.config().setWriteBufferWaterMark(new WriteBufferWaterMark(0, 1));
    incrementPendingOutboundBytes(channel);
    attachAuthenticatedChannel(sender, channel);

    try {
      assertFalse(channel.isWritable());
      assertThrows(RuntimeException.class, () -> sender.send(new LogEventData()));
      assertEquals(0, sender.getAcceptedWrites());
      assertEquals(0, sender.getOutstandingWrites());
    } finally {
      sender.disconnect();
      channel.finishAndReleaseAll();
    }
  }

  @Test
  void isCanSendReflectsOutstandingWriteBound() throws Exception {
    LogEventSenderNettyImpl sender = newSender();
    EmbeddedChannel channel =
        new EmbeddedChannel(
            new ChannelOutboundHandlerAdapter() {
              @Override
              public void write(
                  io.netty.channel.ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
                // Keep promises pending so the sender's in-flight bound stays saturated.
              }
            });
    attachAuthenticatedChannel(sender, channel);

    try {
      for (int i = 0; i < 1023; i++) {
        sender.send(new LogEventData());
        assertTrue(sender.isCanSend());
      }

      sender.send(new LogEventData());

      assertEquals(1024, sender.getOutstandingWrites());
      assertFalse(sender.isCanSend());
    } finally {
      sender.disconnect();
      channel.finishAndReleaseAll();
    }
  }

  @Test
  void boundsOutstandingWritesAndExposesAsyncFailures() throws Exception {
    LogEventSenderNettyImpl sender = newSender();
    EmbeddedChannel channel =
        new EmbeddedChannel(
            new ChannelOutboundHandlerAdapter() {
              @Override
              public void write(
                  io.netty.channel.ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
                // Keep promises pending so the sender's in-flight bound is exercised.
              }
            });
    attachAuthenticatedChannel(sender, channel);

    try {
      for (int i = 0; i < 1024; i++) {
        sender.send(new LogEventData());
      }

      assertEquals(1024, sender.getOutstandingWrites());
      assertEquals(1024, sender.getAcceptedWrites());
      assertThrows(RuntimeException.class, () -> sender.send(new LogEventData()));
    } finally {
      sender.disconnect();
      channel.finishAndReleaseAll();
    }

    LogEventSenderNettyImpl failingSender = newSender();
    EmbeddedChannel failingChannel =
        new EmbeddedChannel(
            new ChannelOutboundHandlerAdapter() {
              @Override
              public void write(
                  io.netty.channel.ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
                promise.setFailure(new IOException("write failed"));
              }
            });
    attachAuthenticatedChannel(failingSender, failingChannel);

    try {
      failingSender.send(new LogEventData());

      assertEquals(1, failingSender.getAcceptedWrites());
      assertEquals(1, failingSender.getAsynchronousWriteFailures());
      assertEquals(0, failingSender.getOutstandingWrites());
    } finally {
      failingSender.disconnect();
      failingChannel.finishAndReleaseAll();
    }
  }

  private static LogEventSenderNettyImpl newSender() {
    return new LogEventSenderNettyImpl(
        "localhost", 1, new LogEventDataIoGsonImpl(), new Timer(true));
  }

  private static void attachAuthenticatedChannel(
      LogEventSenderNettyImpl sender, EmbeddedChannel channel) throws Exception {
    writeField(sender, "activeChannel", channel);
    writeField(sender, "isAuthSent", true);
  }

  private static Object readBootstrap(LogEventSenderNettyImpl sender) throws Exception {
    Field field = LogEventSenderNettyImpl.class.getDeclaredField("bootstrap");
    field.setAccessible(true);
    return field.get(sender);
  }

  private static void writeField(Object target, String name, Object value) throws Exception {
    Field field = LogEventSenderNettyImpl.class.getDeclaredField(name);
    field.setAccessible(true);
    field.set(target, value);
  }

  private static void incrementPendingOutboundBytes(EmbeddedChannel channel) throws Exception {
    Method method =
        ChannelOutboundBuffer.class.getDeclaredMethod("incrementPendingOutboundBytes", long.class);
    method.setAccessible(true);
    method.invoke(channel.unsafe().outboundBuffer(), 2L);
  }
}
