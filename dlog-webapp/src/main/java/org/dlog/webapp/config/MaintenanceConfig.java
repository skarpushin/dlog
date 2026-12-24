package org.dlog.webapp.config;

import java.time.Duration;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.StoredLogsService;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.dlog.webapp.tasks.LogsCleanUpScheduledTask;
import org.dlog.webapp.tasks.impl.LogsCleanUpScheduledTaskImpl;
import org.dlog.webapp.utils.HumanReadableSize;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Provides the scheduled maintenance of the stored logs. */
@Configuration
@EnableScheduling
public class MaintenanceConfig {

  @Bean
  LogsCleanUpScheduledTask cleanupTask(
      SpanRowService spanRowService,
      LogLinesIoService logLinesIoService,
      StoredLogsService storedLogsService,
      StoredLogsSizeCache storedLogsSizeCache,
      @Value("${maintenance.cleanup.maxage-days:45}") int maxAgeDays,
      @Value("${logdata.storage.base-path}") String basePath,
      @Value("${maintenance.max-logs-size}") String maxLogsSize) {
    return new LogsCleanUpScheduledTaskImpl(
        spanRowService,
        storedLogsService,
        logLinesIoService,
        storedLogsSizeCache,
        Duration.ofDays(maxAgeDays),
        HumanReadableSize.humanReadableSizeToByteCount(maxLogsSize),
        basePath);
  }
}
