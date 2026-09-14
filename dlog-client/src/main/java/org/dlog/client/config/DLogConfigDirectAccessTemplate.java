package org.dlog.client.config;

import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.MicroserviceExecutionInfo;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

public abstract class DLogConfigDirectAccessTemplate extends DLogConfigTemplate {

  @Bean
  @ConditionalOnProperty(DISTRIBUTED_LOGS)
  LogEventSender logEventSender(
      @Value("${dlog.server.host}") String host,
      @Value("${dlog.server.port}") int port,
      @Value("${dlog.server.user}") String user,
      @Value("${dlog.server.password}") String password,
      MicroserviceExecutionInfo microserviceExecutionInfo) {

    return DLogConfigNettyMethods.buildNettySender(
        host, port, user, password, microserviceExecutionInfo);
  }
}
