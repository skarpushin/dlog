package org.dlog.client.config;

import com.google.common.base.Preconditions;
import org.dlog.client.appender.api.LogEventDataMapper;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.MicroserviceExecutionInfo;
import org.dlog.client.appender.logback.DLogAppenderLogback;
import org.dlog.client.appender.logback.LogEventDataAdapterFactoryLogbackImpl;
import org.dlog.client.appender.sender.netty.LogEventSenderNettyImpl;

/**
 * Provides Logback-specific shortcut methods for client configuration, mirroring {@link
 * DLogConfigNettyMethods} for applications that use Logback (for example the default Spring Boot
 * logging stack). Applications still define their own beans, and the README describes the usage.
 */
public final class DLogConfigLogbackMethods {
  private DLogConfigLogbackMethods() {}

  /**
   * Builds the default Netty sender and wires the Logback appender, mirroring {@link
   * DLogConfigNettyMethods#buildNettySender}.
   *
   * @return {@link LogEventSender} using {@link LogEventSenderNettyImpl} with default settings
   */
  public static LogEventSender buildNettySender(
      String host,
      int port,
      String user,
      String password,
      MicroserviceExecutionInfo microserviceExecutionInfo) {
    return DLogNettySenders.buildNettySender(
        host,
        port,
        user,
        password,
        microserviceExecutionInfo,
        DLogConfigLogbackMethods::injectDLogAppenderDependencies);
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
