package org.dlog.webapp.config;

import com.google.gson.Gson;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.db.dao.SpanRowDao;
import org.dlog.webapp.inbound.via_own_server.handlers.PersistDispatcher;
import org.dlog.webapp.inbound.via_own_server.handlers.ShardedPersistDispatcher;
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.logs_persister.StoredLogsService;
import org.dlog.webapp.logs_persister.TraceEventsEnricher;
import org.dlog.webapp.logs_persister.impl.ExceptionHashCalculatorImpl;
import org.dlog.webapp.logs_persister.impl.LogLinesIoServiceFileBasedImpl;
import org.dlog.webapp.logs_persister.impl.LogsPersistServiceImpl;
import org.dlog.webapp.logs_persister.impl.OwnCodePackagesImpl;
import org.dlog.webapp.logs_persister.impl.StoredLogsServiceImpl;
import org.dlog.webapp.logs_persister.impl.TraceEventsEnricherImpl;
import org.dlog.webapp.metrics.LogEventsRateCounter;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.dlog.webapp.metrics.impl.LogEventsRateCounterImpl;
import org.dlog.webapp.metrics.impl.StoredLogsSizeCacheImpl;
import org.dlog.webapp.traces.RawTraceRenderer;
import org.dlog.webapp.traces.impl.RawTraceRendererImpl;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Provides the pipeline which receives log events, stores them and keeps the log files, and the
 * services which read the stored data for the trace pages.
 */
@Configuration
@Import(CommonBeansConfig.class)
public class LogsPersistConfig {

  @Bean
  ExceptionHashCalculator exceptionHashCalculator() {
    return new ExceptionHashCalculatorImpl();
  }

  @Bean
  OwnCodePackages ownCodePackages(OwnCodePackageRowService ownCodePackageRowService) {
    return new OwnCodePackagesImpl(
        ownCodePackageRowService, System::currentTimeMillis, OwnCodePackages.REFRESH_INTERVAL);
  }

  @Bean
  LogEventsRateCounter logEventsRateCounter() {
    return new LogEventsRateCounterImpl(System::currentTimeMillis);
  }

  @Bean
  StoredLogsSizeCache storedLogsSizeCache(@Value("${logdata.storage.base-path}") String basePath) {
    return new StoredLogsSizeCacheImpl(basePath, System::currentTimeMillis);
  }

  @Bean
  LogLinesIoService linesIoService(
      @Value("${logdata.storage.base-path}") String basePath,
      @Value("${logs-persist.shards:4}") int persistShards,
      StoredLogsSizeCache storedLogsSizeCache) {
    return new LogLinesIoServiceFileBasedImpl(
        basePath,
        persistShards,
        LogsPersistServiceImpl.MAX_AGE,
        LogsPersistServiceImpl.MAINTENANCE_INTERVAL,
        storedLogsSizeCache);
  }

  @Bean
  StoredLogsService storedLogsService(
      SpanRowService spanRowService,
      LogLinesIoService logLinesIoService,
      ExceptionHashRowService exceptionHashRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      StoredLogsSizeCache storedLogsSizeCache) {
    return new StoredLogsServiceImpl(
        spanRowService,
        exceptionInstanceRowService,
        exceptionHashRowService,
        logLinesIoService,
        storedLogsSizeCache);
  }

  /** Groups the received events by trace and hands them to the persister in batches. */
  @Bean
  PersistDispatcher persistDispatcher(
      LogsPersistService logsPersistService,
      @Value("${logs-persist.shards:4}") int persistShards,
      @Value("${logs-persist.max-batch:100}") int persistMaxBatch) {
    return new ShardedPersistDispatcher(logsPersistService, persistShards, persistMaxBatch);
  }

  @Bean
  TraceEventsEnricher traceEventsEnricher(
      ExceptionHashCalculator exceptionHashCalculator, OwnCodePackages ownCodePackages, Gson gson) {
    return new TraceEventsEnricherImpl(exceptionHashCalculator, ownCodePackages, gson);
  }

  /** Writes traces as plain text, for the raw pages of the Web UI. */
  @Bean
  RawTraceRenderer rawTraceRenderer(
      SpanRowService spanRowService, LogLinesIoService logLinesIoService) {
    return new RawTraceRendererImpl(spanRowService, logLinesIoService);
  }

  @Bean
  LogsPersistService logsPersistService(
      SpanRowService spanRowService,
      LogLinesIoService logLinesIoService,
      SpanRowDao spanRowDao,
      ExceptionHashRowService exceptionHashRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      LogEventsRateCounter logEventsRateCounter,
      ExceptionHashCalculator exceptionHashCalculator,
      OwnCodePackages ownCodePackages,
      @Value("${logs-persist.shards:4}") int persistShards) {
    return new LogsPersistServiceImpl(
        spanRowService,
        logLinesIoService,
        spanRowDao,
        exceptionHashRowService,
        exceptionInstanceRowService,
        logEventsRateCounter,
        exceptionHashCalculator,
        ownCodePackages,
        persistShards);
  }
}
