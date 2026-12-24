package org.dlog.webapp.config;

import org.apache.commons.lang3.SystemUtils;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.MicroserviceExecutionInfo;
import org.dlog.client.appender.impl.MicroserviceExecutionInfoStaticImpl;
import org.dlog.client.appender.log4j2.DLogAppender;
import org.dlog.client.appender.log4j2.DLogAppenderHealthIndicator;
import org.dlog.client.code.runnables.DLogTaskDecorator;
import org.dlog.client.code.web.DLogServletFilter;
import org.dlog.client.code.web.DLogUserToLogContextFilter;
import org.dlog.client.config.DLogConfigServletMethods;
import org.dlog.webapp.inbound.via_own_server.handlers.PersistDispatcher;
import org.dlog.webapp.own_logs.DLogAppenderConfiguredCondition;
import org.dlog.webapp.own_logs.impl.OwnLogEventSenderImpl;
import org.dlog.webapp.own_logs.impl.OwnLogsEnablerImpl;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

/**
 * Makes DLog send its own log events into itself, so that the Web UI shows what the backend logged
 * under the service name {@code dlog}.
 *
 * <p>The DLog appender takes the events from Log4j2 and {@link OwnLogEventSenderImpl} hands them to
 * the same {@link PersistDispatcher} which serves the clients connected over TCP. Each HTTP request
 * and each invocation of a {@code @Scheduled} method gets a trace of its own.
 *
 * <p>The delivery of the events starts when the application is ready, see {@link
 * OwnLogsEnablerImpl}. Until then the appender only buffers them.
 *
 * <p>The threads which persist log events keep their log events in the local log only: a line
 * logged while an event is persisted would be persisted again and log again, without end.
 *
 * <p>Everything of this configuration is active as long as the logging configuration of the
 * application contains the DLog appender.
 */
@Configuration
@Conditional(DLogAppenderConfiguredCondition.class)
public class OwnLogsConfig {

  /** Opens a trace for every HTTP request and fills in the action and the IP address of it. */
  @Bean
  FilterRegistrationBean<DLogServletFilter> dLogServletFilter() {
    return DLogConfigServletMethods.servletFilter();
  }

  /** Puts the authenticated user of a request into the trace of the request. */
  @Bean
  DLogUserToLogContextFilter dLogUserToLogContextFilter() {
    return new DLogUserToLogContextFilter();
  }

  /**
   * Keeps the user filter out of the application-wide chain of filters, because Spring Security
   * adds it to its own chain only.
   */
  @Bean
  FilterRegistrationBean<DLogUserToLogContextFilter> dLogUserToLogContextFilterRegistration(
      DLogUserToLogContextFilter filter) {
    FilterRegistrationBean<DLogUserToLogContextFilter> ret = new FilterRegistrationBean<>();
    ret.setFilter(filter);
    ret.setEnabled(false);
    return ret;
  }

  /** Opens a root span for every invocation of a {@code @Scheduled} method. */
  @Bean
  ThreadPoolTaskSchedulerCustomizer dLogTaskDecorator() {
    return taskScheduler -> taskScheduler.setTaskDecorator(new DLogTaskDecorator());
  }

  /** Describes the running node for the log events of DLog itself. */
  @Bean
  MicroserviceExecutionInfo microserviceExecutionInfo(
      @Value("${git.branch}") String branch, @Value("${git.commit.id.abbrev}") String commit) {
    return new MicroserviceExecutionInfoStaticImpl(
        "dlog", branch + "-" + commit, null, SystemUtils.getHostName());
  }

  /**
   * Creates the sender which delivers the log events of DLog itself to the persistence of this
   * server.
   */
  @Bean
  LogEventSender ownLogEventSender(PersistDispatcher persistDispatcher) {
    return new OwnLogEventSenderImpl(persistDispatcher);
  }

  /** Enables DLog's own logs when the application is ready, see {@link OwnLogsEnablerImpl}. */
  @Bean
  ApplicationListener<ApplicationReadyEvent> ownLogsEnabler(
      LogEventSender ownLogEventSender, MicroserviceExecutionInfo microserviceExecutionInfo) {
    return new OwnLogsEnablerImpl(ownLogEventSender, microserviceExecutionInfo);
  }

  /** Reports the buffer of the DLog appender through the health endpoint. */
  @Bean
  DLogAppenderHealthIndicator dLogAppenderHealthIndicator() {
    return new DLogAppenderHealthIndicator(DLogAppender.INSTANCE);
  }
}
