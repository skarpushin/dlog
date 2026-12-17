package org.dlog.webapp.config;

import com.google.gson.Gson;
import java.time.Duration;
import javax.sql.DataSource;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.db.dao.SpanRowDao;
import org.dlog.webapp.db.dao.SpanRowDaoImpl;
import org.dlog.webapp.db.dao.SpanRowParameterSourceBuilder;
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.logs_persister.TraceEventsEnricher;
import org.dlog.webapp.logs_persister.impl.ExceptionHashCalculatorImpl;
import org.dlog.webapp.logs_persister.impl.LogLinesIoServiceFileBasedImpl;
import org.dlog.webapp.logs_persister.impl.LogsPersistServiceImpl;
import org.dlog.webapp.logs_persister.impl.TraceEventsEnricherImpl;
import org.dlog.webapp.metrics.IndexDbSizeProvider;
import org.dlog.webapp.metrics.LogEventsRateCounter;
import org.dlog.webapp.metrics.MetricsService;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.dlog.webapp.metrics.impl.MariaDbIndexDbSizeProvider;
import org.dlog.webapp.metrics.impl.MetricsServiceImpl;
import org.dlog.webapp.metrics.impl.PostgresIndexDbSizeProvider;
import org.dlog.webapp.tasks.LogsCleanUpScheduledTask;
import org.dlog.webapp.utils.HumanReadableSize;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.summerb.easycrud.scaffold.EasyCrudScaffold;

@Configuration
@Import(value = {CommonBeansConfig.class})
@EnableScheduling
public class ServicesConfig {

  private @Autowired EasyCrudScaffold easyCrudScaffold;

  @Bean
  LogsCleanUpScheduledTask cleanupTask(
      SpanRowService spanRowService,
      LogLinesIoService logLinesIoService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      StoredLogsSizeCache storedLogsSizeCache,
      @Value("${maintenance.cleanup.maxage-days:45}") int maxAgeDays,
      @Value("${logdata.storage.base-path}") String basePath,
      @Value("${maintenance.max-logs-size}") String maxLogsSize) {
    return new LogsCleanUpScheduledTask(
        spanRowService,
        exceptionInstanceRowService,
        logLinesIoService,
        storedLogsSizeCache,
        Duration.ofDays(maxAgeDays),
        HumanReadableSize.humanReadableSizeToByteCount(maxLogsSize),
        basePath);
  }

  @Bean
  SpanRowService spanRowService() {
    return easyCrudScaffold.fromService(
        SpanRowService.class, SpanRowService.TERM, "spans", new SpanRowParameterSourceBuilder());
  }

  @Bean
  SpanRowDao spanRowDao(DataSource dataSource) {
    return new SpanRowDaoImpl(dataSource, new SpanRowParameterSourceBuilder());
  }

  @Bean
  ExceptionInstanceRowService exceptionInstanceRowService() {
    return easyCrudScaffold.fromService(
        ExceptionInstanceRowService.class, ExceptionInstanceRowService.TERM, "exception_instances");
  }

  @Bean
  ExceptionHashRowService exceptionHashRowService() {
    return easyCrudScaffold.fromService(
        ExceptionHashRowService.class, ExceptionHashRowService.TERM, "exception_hashes");
  }

  @Bean
  ExceptionHashCalculator exceptionHashCalculator() {
    return new ExceptionHashCalculatorImpl();
  }

  @Bean
  OwnCodePackageRowService ownCodePackageRowService() {
    return easyCrudScaffold.fromService(
        OwnCodePackageRowService.class, OwnCodePackageRowService.TERM, "own_code_packages");
  }

  @Bean
  OwnCodePackages ownCodePackages(OwnCodePackageRowService ownCodePackageRowService) {
    return new OwnCodePackages(
        ownCodePackageRowService, System::currentTimeMillis, OwnCodePackages.REFRESH_INTERVAL);
  }

  @Bean
  TraceEventsEnricher traceEventsEnricher(
      ExceptionHashCalculator exceptionHashCalculator, OwnCodePackages ownCodePackages, Gson gson) {
    return new TraceEventsEnricherImpl(exceptionHashCalculator, ownCodePackages, gson);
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

  @Bean
  LogEventsRateCounter logEventsRateCounter() {
    return new LogEventsRateCounter(System::currentTimeMillis);
  }

  @Bean
  StoredLogsSizeCache storedLogsSizeCache(@Value("${logdata.storage.base-path}") String basePath) {
    return new StoredLogsSizeCache(basePath, System::currentTimeMillis);
  }

  @Bean
  MetricsService metricsService(
      DataSource dataSource,
      StoredLogsSizeCache storedLogsSizeCache,
      LogEventsRateCounter logEventsRateCounter,
      ObjectProvider<IndexDbSizeProvider> indexDbSizeProvider) {
    return new MetricsServiceImpl(
        dataSource,
        storedLogsSizeCache,
        logEventsRateCounter,
        indexDbSizeProvider.getIfAvailable());
  }

  @Bean
  @Profile("db-postgresql")
  IndexDbSizeProvider postgresIndexDbSizeProvider(DataSource dataSource) {
    return new PostgresIndexDbSizeProvider(new JdbcTemplate(dataSource));
  }

  @Bean
  @Profile("db-mariadb")
  IndexDbSizeProvider mariaDbIndexDbSizeProvider(DataSource dataSource) {
    return new MariaDbIndexDbSizeProvider(new JdbcTemplate(dataSource));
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
}
