package org.dlog.client.config;

import com.google.common.base.Preconditions;
import java.util.Timer;
import org.dlog.client.appender.api.LogEventDataMapper;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.MicroserviceExecutionInfo;
import org.dlog.client.appender.impl.LogEventDataMapperImpl;
import org.dlog.client.appender.impl.LogEventDataMapperNoTraceIdFixImpl;
import org.dlog.client.appender.log4j2.DLogAppender;
import org.dlog.client.appender.log4j2.LogEventDataAdapterFactoryLog4j2Impl;
import org.dlog.client.appender.sender.netty.LogEventSenderNettyImpl;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.io.LogEventDataIoGsonImpl;
import org.dlog.shared.netty.DLogCredentialsMapper;

/**
 * This is a utility class that you can use as a shortcut for client configuration. If default
 * behavior works for you, just re-use these methods. You still need to define beans. Please refer
 * to README for usage details
 */
public class DLogConfigNettyMethods {

  /**
   * @return {@link LogEventSender} using {@link LogEventSenderNettyImpl} with default settings, and
   *     * also injects dependencies into Appender. Feel free copy-paste this code into your config
   *     if you * need to adjust initialization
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
        DLogAppender.INSTANCE != null,
        "DLogAppender.INSTANCE is null which means that your current log4j configuration is not using this logger. "
            + "Either add this logger to you logging configuration OR do not attempt to initialize DLog config");

    LogEventDataMapper logEventDataMapper = buildLogEventDataMapper(microserviceExecutionInfo);

    DLogAppender.INSTANCE.setLogEventDataAdapterFactory(new LogEventDataAdapterFactoryLog4j2Impl());
    DLogAppender.INSTANCE.setLogEventSender(logEventSender);
    DLogAppender.INSTANCE.setLogEventDataMapper(logEventDataMapper);

    DLogAppender.INSTANCE.enable();
  }

  /**
   * Builds the standard event mapper, shared by the Log4j2 and Logback wiring helpers, so wire
   * events look the same regardless of the logging backend.
   *
   * @param microserviceExecutionInfo describes the running microservice; included into every event
   * @return mapper producing wire events from adapted logging events
   */
  public static LogEventDataMapper buildLogEventDataMapper(
      MicroserviceExecutionInfo microserviceExecutionInfo) {
    return new LogEventDataMapperNoTraceIdFixImpl(
        new LogEventDataMapperImpl(microserviceExecutionInfo),
        DLogContextHolder.getStrategy().getdLogContextFactory().getTraceIdGenerator());
  }
}
