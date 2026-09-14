package org.dlog.client.config;

import org.apache.commons.lang3.SystemUtils;
import org.dlog.client.appender.api.MicroserviceExecutionInfo;
import org.dlog.client.appender.impl.MicroserviceExecutionInfoStaticImpl;
import org.dlog.client.appender.log4j2.DLogAppender;
import org.dlog.client.appender.log4j2.DLogAppenderHealthIndicator;
import org.dlog.client.appender.log4j2.DLogCloserOnApplicationStartFailure;
import org.dlog.client.code.web.DLogServletFilter;
import org.dlog.client.code.web.DLogUserToLogContextFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;

public abstract class DLogConfigTemplate {
  public static final String DISTRIBUTED_LOGS = "feature.distributed-logging";

  @ConditionalOnProperty(name = DISTRIBUTED_LOGS, havingValue = "false", matchIfMissing = true)
  @Bean
  String turnDLogAppenderOff() {
    // When Distributed logs feature is disabled (i.e. during local dev) we also disable
    // DLogAppender. If we don't do this, then log lines will be accumulated in memory, which is
    // undesirable
    DLogAppender.INSTANCE.disable();
    return "ok";
  }

  @Bean
  @ConditionalOnProperty(DISTRIBUTED_LOGS)
  MicroserviceExecutionInfo microserviceExecutionInfo(
      @Value("${git.branch}") String branch, @Value("${git.commit.id.abbrev}") String commit) {

    return new MicroserviceExecutionInfoStaticImpl(
        getServiceName(),
        branch + "-" + commit,
        null, // Server will set it itself
        SystemUtils.getHostName());
  }

  protected abstract String getServiceName();

  @Bean
  @ConditionalOnProperty(DISTRIBUTED_LOGS)
  DLogAppenderHealthIndicator dLogAppenderHealthIndicator() {
    return new DLogAppenderHealthIndicator();
  }

  @Bean
  DLogCloserOnApplicationStartFailure dLogCloser() {
    return new DLogCloserOnApplicationStartFailure();
  }

  @Bean
  public FilterRegistrationBean<DLogServletFilter> dLogServletFilter() {
    // NOTE: Even if DLog itself is turned off (which is most likely during development, it is very
    // convenient to see request id in logs
    return DLogConfigServletMethods.servletFilter();
  }

  @Bean
  public DLogUserToLogContextFilter dLogUserToLogContextFilter() {
    return new DLogUserToLogContextFilter();
  }

  /**
   * This is needed to make sure dLogUserToLogContextFilter would not end up in both chains --
   * application chain and spring security chain. We need it only in latter
   */
  @Bean
  public FilterRegistrationBean<DLogUserToLogContextFilter> dLogUserToLogContextFilterRegistration(
      DLogUserToLogContextFilter filter) {
    FilterRegistrationBean<DLogUserToLogContextFilter> ret = new FilterRegistrationBean<>();
    ret.setFilter(filter);
    ret.setEnabled(false);
    return ret;
  }
}
