package org.dlog.client.config;

import com.google.common.base.Preconditions;
import java.util.Timer;
import org.dlog.client.appender.api.LogEventDataMapper;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.MicroserviceExecutionInfo;
import org.dlog.client.appender.logback.DLogAppenderLogback;
import org.dlog.client.appender.logback.LogEventDataAdapterFactoryLogbackImpl;
import org.dlog.client.appender.sender.netty.LogEventSenderNettyImpl;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.io.LogEventDataIoGsonImpl;
import org.dlog.shared.netty.DLogCredentialsMapper;

/**
 * This is a Logback counterpart of {@link DLogConfigNettyMethods}: a utility class that you can use
 * as a shortcut for client configuration when your application uses Logback (e.g. the default
 * Spring Boot logging stack). If default behavior works for you, just re-use these methods. You
 * still need to define beans. Please refer to README for usage details
 */
public class DLogConfigLogbackMethods {

  /**
   * @return {@link LogEventSender} using {@link LogEventSenderNettyImpl} with default settings, and
   *     also injects dependencies into the Logback appender. Feel free copy-paste this code into
   *     your config if you need to adjust initialization
   */
  public static LogEventSender buildNettySender(
      String host,
      int port,
      String user,
      String password,
      MicroserviceExecutionInfo microserviceExecutionInfo) {

    LogEventSenderNettyImpl logEventSender =
        new LogEventSenderNettyImpl(host, port, new LogEventDataIoGsonImpl(), new Timer());

    injectDLogAppenderDependencies(microserviceExecutionInfo, logEventSender);

    LogEventData authPacket = DLogCredentialsMapper.map(new DLogCredentials(user, password));
    logEventSender.connectAsync(authPacket);
    return logEventSender;
  }

  public static void injectDLogAppenderDependencies(
      MicroserviceExecutionInfo microserviceExecutionInfo, LogEventSender logEventSender) {
    Preconditions.checkState(
        DLogAppenderLogback.INSTANCE != null,
        "DLogAppenderLogback.INSTANCE is null which means that your current logback configuration is not using this appender. "
            + "Either add it to your logging configuration (see README) OR do not attempt to initialize DLog config");

    LogEventDataMapper logEventDataMapper =
        DLogConfigNettyMethods.buildLogEventDataMapper(microserviceExecutionInfo);

    DLogAppenderLogback.INSTANCE.setLogEventDataAdapterFactory(
        new LogEventDataAdapterFactoryLogbackImpl());
    DLogAppenderLogback.INSTANCE.setLogEventSender(logEventSender);
    DLogAppenderLogback.INSTANCE.setLogEventDataMapper(logEventDataMapper);

    DLogAppenderLogback.INSTANCE.enable();
  }
}
