package org.dlog.client.config;

import java.util.Timer;
import java.util.function.BiConsumer;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.MicroserviceExecutionInfo;
import org.dlog.client.appender.sender.netty.LogEventSenderNettyImpl;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.io.LogEventDataIoGsonImpl;
import org.dlog.shared.netty.DLogCredentialsMapper;

/**
 * Builds the default Netty sender and brings it into use for a logging framework. The appender of
 * the framework is wired to the sender first and the sender connects afterwards, so that the first
 * event the appender forwards finds the sender already in place.
 */
final class DLogNettySenders {
  private DLogNettySenders() {}

  /**
   * Builds the default Netty sender with default settings, wires the appender of the logging
   * framework to it and makes it connect.
   *
   * @param appenderInjection wires the appender of the logging framework to the sender
   * @return the sender, which is connecting or connected already
   */
  static LogEventSender buildNettySender(
      String host,
      int port,
      String user,
      String password,
      MicroserviceExecutionInfo microserviceExecutionInfo,
      BiConsumer<MicroserviceExecutionInfo, LogEventSender> appenderInjection) {
    LogEventSenderNettyImpl logEventSender =
        new LogEventSenderNettyImpl(host, port, new LogEventDataIoGsonImpl(), new Timer());
    appenderInjection.accept(microserviceExecutionInfo, logEventSender);
    LogEventData authPacket = DLogCredentialsMapper.map(new DLogCredentials(user, password));
    logEventSender.connectAsync(authPacket);
    return logEventSender;
  }
}
