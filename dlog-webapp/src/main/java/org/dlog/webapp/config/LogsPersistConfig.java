package org.dlog.webapp.config;

import com.google.gson.Gson;
import java.time.Duration;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowDao;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.dao.FileShardBlockRowDao;
import org.dlog.webapp.db.dao.FileShardBlockRowService;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.db.dao.SpanRowDao;
import org.dlog.webapp.inbound.via_own_server.handlers.PersistDispatcher;
import org.dlog.webapp.inbound.via_own_server.handlers.ShardedPersistDispatcher;
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;
import org.dlog.webapp.logs_persister.FileShardBlockDirectory;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistListener;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.logs_persister.StoredLogsService;
import org.dlog.webapp.logs_persister.TraceEventsEnricher;
import org.dlog.webapp.logs_persister.impl.ExceptionHashCalculatorImpl;
import org.dlog.webapp.logs_persister.impl.FileShardBlockDirectoryImpl;
import org.dlog.webapp.logs_persister.impl.LogLinesIoServiceShardFilesImpl;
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
import org.dlog.webapp.utils.HumanReadableSize;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Provides the pipeline which receives log events, stores them and keeps the stored log lines, and
 * the services which read the stored data for the trace pages.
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
  FileShardBlockDirectory fileShardBlockDirectory(
      FileShardBlockRowService fileShardBlockRowService,
      FileShardBlockRowDao fileShardBlockRowDao) {
    return new FileShardBlockDirectoryImpl(fileShardBlockRowService, fileShardBlockRowDao);
  }

  /** The pending blocks are written to their file shards when the application stops. */
  @Bean(destroyMethod = "close")
  LogLinesIoService linesIoService(
      @Value("${logdata.storage.base-path}") String basePath,
      @Value("${logs-persist.shards}") int persistShards,
      @Value("${logdata.storage.shard-max-size}") String fileShardMaxSize,
      @Value("${logdata.storage.block-raw-size}") String blockRawSize,
      @Value("${logdata.storage.block-max-pending-age-seconds}") int blockMaxPendingAgeSeconds,
      FileShardBlockDirectory fileShardBlockDirectory,
      StoredLogsSizeCache storedLogsSizeCache) {
    return new LogLinesIoServiceShardFilesImpl(
        basePath,
        persistShards,
        HumanReadableSize.humanReadableSizeToByteCount(fileShardMaxSize),
        Math.toIntExact(HumanReadableSize.humanReadableSizeToByteCount(blockRawSize)),
        Duration.ofSeconds(blockMaxPendingAgeSeconds),
        fileShardBlockDirectory,
        storedLogsSizeCache);
  }

  @Bean
  StoredLogsService storedLogsService(
      SpanRowService spanRowService,
      LogLinesIoService logLinesIoService,
      ExceptionHashRowService exceptionHashRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      FileShardBlockRowService fileShardBlockRowService,
      StoredLogsSizeCache storedLogsSizeCache) {
    return new StoredLogsServiceImpl(
        spanRowService,
        exceptionInstanceRowService,
        exceptionHashRowService,
        fileShardBlockRowService,
        logLinesIoService,
        storedLogsSizeCache);
  }

  /** Groups the received events by trace and hands them to the persister in batches. */
  @Bean
  PersistDispatcher persistDispatcher(
      LogsPersistService logsPersistService,
      @Value("${logs-persist.shards}") int persistShards,
      @Value("${logs-persist.max-batch}") int persistMaxBatch) {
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
      ExceptionInstanceRowDao exceptionInstanceRowDao,
      LogEventsRateCounter logEventsRateCounter,
      ExceptionHashCalculator exceptionHashCalculator,
      OwnCodePackages ownCodePackages,
      LogsPersistListener logsPersistListener,
      @Value("${logs-persist.shards}") int persistShards) {
    return new LogsPersistServiceImpl(
        spanRowService,
        logLinesIoService,
        spanRowDao,
        exceptionHashRowService,
        exceptionInstanceRowService,
        exceptionInstanceRowDao,
        logEventsRateCounter,
        exceptionHashCalculator,
        ownCodePackages,
        logsPersistListener,
        persistShards);
  }
}
