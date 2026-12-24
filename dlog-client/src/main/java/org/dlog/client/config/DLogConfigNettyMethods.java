package org.dlog.client.config;

import com.google.common.base.Preconditions;
import org.dlog.client.appender.api.LogEventDataMapper;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.MicroserviceExecutionInfo;
import org.dlog.client.appender.impl.LogEventDataMapperImpl;
import org.dlog.client.appender.impl.LogEventDataMapperNoTraceIdFixImpl;
import org.dlog.client.appender.log4j2.DLogAppender;
import org.dlog.client.appender.log4j2.LogEventDataAdapterFactoryLog4j2Impl;
import org.dlog.client.appender.sender.netty.LogEventSenderNettyImpl;
import org.dlog.client.code.DLogContextHolder;

/**
 * Provides shortcut methods for client configuration; applications still define their own beans,
 * and the README describes the usage.
 */
public final class DLogConfigNettyMethods {
  private DLogConfigNettyMethods() {}

  /**
   * Builds the default Netty sender and wires the Log4j2 appender.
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
        DLogConfigNettyMethods::injectDLogAppenderDependencies);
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
   * @param microserviceExecutionInfo describes the running microservice and is included into every
   *     event
   * @return mapper producing wire events from adapted logging events
   */
  public static LogEventDataMapper buildLogEventDataMapper(
      MicroserviceExecutionInfo microserviceExecutionInfo) {
    return new LogEventDataMapperNoTraceIdFixImpl(
        new LogEventDataMapperImpl(microserviceExecutionInfo),
        DLogContextHolder.getStrategy().getdLogContextFactory().getTraceIdGenerator());
  }
}
