package org.dlog.webapp.own_logs.impl;

import com.google.common.base.Preconditions;
import org.dlog.client.appender.api.LogEventSender;
import org.dlog.client.appender.api.MicroserviceExecutionInfo;
import org.dlog.client.appender.log4j2.DLogAppender;
import org.dlog.client.config.DLogConfigNettyMethods;
import org.dlog.webapp.own_logs.NoPersistThreadFilter;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

/**
 * Enables the DLog appender with the sender of the own logs when the application is ready. Until
 * then the appender only buffers its events, so that nothing of DLog itself is persisted while the
 * application is still being assembled. See {@link org.dlog.webapp.config.OwnLogsConfig} for the
 * place of the appender in the application.
 */
public class OwnLogsEnablerImpl implements ApplicationListener<ApplicationReadyEvent> {
  private final LogEventSender ownLogEventSender;
  private final MicroserviceExecutionInfo microserviceExecutionInfo;

  public OwnLogsEnablerImpl(
      LogEventSender ownLogEventSender, MicroserviceExecutionInfo microserviceExecutionInfo) {
    Preconditions.checkNotNull(ownLogEventSender, "ownLogEventSender required");
    Preconditions.checkNotNull(microserviceExecutionInfo, "microserviceExecutionInfo required");
    this.ownLogEventSender = ownLogEventSender;
    this.microserviceExecutionInfo = microserviceExecutionInfo;
  }

  /**
   * Gives the appender the {@link NoPersistThreadFilter} with the sender of the own logs and
   * enables it. The events which the appender buffered before are delivered first.
   *
   * @param event reports that the application is ready
   */
  @Override
  public void onApplicationEvent(ApplicationReadyEvent event) {
    DLogAppender.INSTANCE.addFilter(new NoPersistThreadFilter());
    DLogConfigNettyMethods.injectDLogAppenderDependencies(
        microserviceExecutionInfo, ownLogEventSender);
  }
}
