package org.dlog.webapp.config;

import javax.sql.DataSource;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowDao;
import org.dlog.webapp.db.dao.ExceptionInstanceRowDaoImpl;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.dao.FileShardBlockRowDao;
import org.dlog.webapp.db.dao.FileShardBlockRowDaoImpl;
import org.dlog.webapp.db.dao.FileShardBlockRowService;
import org.dlog.webapp.db.dao.IngestionCredentialRowService;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.db.dao.SpanRowDao;
import org.dlog.webapp.db.dao.SpanRowDaoImpl;
import org.dlog.webapp.db.dao.SpanRowParameterSourceBuilder;
import org.dlog.webapp.db.validation.IngestionCredentialRowValidation;
import org.dlog.webapp.db.validation.OwnCodePackageRowValidation;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.summerb.easycrud.scaffold.EasyCrudScaffold;
import org.summerb.validation.ValidationContextFactory;

/** Provides the row services and the DAOs of the logs index tables. */
@Configuration
public class DataAccessConfig {

  private final EasyCrudScaffold easyCrudScaffold;

  public DataAccessConfig(EasyCrudScaffold easyCrudScaffold) {
    this.easyCrudScaffold = easyCrudScaffold;
  }

  @Bean
  SpanRowService spanRowService() {
    return easyCrudScaffold.fromService(
        SpanRowService.class, SpanRowService.TERM, "spans", new SpanRowParameterSourceBuilder());
  }

  @Bean
  SpanRowDao spanRowDao(DataSource dataSource, PlatformTransactionManager transactionManager) {
    return new SpanRowDaoImpl(dataSource, new SpanRowParameterSourceBuilder(), transactionManager);
  }

  @Bean
  FileShardBlockRowDao fileShardBlockRowDao(DataSource dataSource) {
    return new FileShardBlockRowDaoImpl(dataSource);
  }

  @Bean
  ExceptionInstanceRowDao exceptionInstanceRowDao(
      DataSource dataSource, PlatformTransactionManager transactionManager) {
    return new ExceptionInstanceRowDaoImpl(dataSource, transactionManager);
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
  OwnCodePackageRowService ownCodePackageRowService(
      ValidationContextFactory validationContextFactory) {
    return easyCrudScaffold.fromService(
        OwnCodePackageRowService.class,
        OwnCodePackageRowService.TERM,
        "own_code_packages",
        new OwnCodePackageRowValidation(validationContextFactory));
  }

  @Bean
  IngestionCredentialRowValidation ingestionCredentialRowValidation(
      ValidationContextFactory validationContextFactory,
      IngestionCredentialRowService ingestionCredentialRowServiceInsecure) {
    return new IngestionCredentialRowValidation(
        validationContextFactory, ingestionCredentialRowServiceInsecure);
  }

  @Bean
  IngestionCredentialRowService ingestionCredentialRowService(
      IngestionCredentialRowValidation ingestionCredentialRowValidation) {
    return easyCrudScaffold.fromService(
        IngestionCredentialRowService.class,
        IngestionCredentialRowService.TERM,
        "ingestion_credentials",
        ingestionCredentialRowValidation);
  }

  @Bean
  IngestionCredentialRowService ingestionCredentialRowServiceInsecure() {
    return easyCrudScaffold.fromService(
        IngestionCredentialRowService.class,
        IngestionCredentialRowService.TERM,
        "ingestion_credentials");
  }

  @Bean
  FileShardBlockRowService fileShardBlockRowService() {
    return easyCrudScaffold.fromService(
        FileShardBlockRowService.class, FileShardBlockRowService.TERM, "file_shard_blocks");
  }
}
