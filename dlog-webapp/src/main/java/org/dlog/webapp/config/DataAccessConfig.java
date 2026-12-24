package org.dlog.webapp.config;

import javax.sql.DataSource;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionHashRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.db.dao.SpanRowDao;
import org.dlog.webapp.db.dao.SpanRowDaoImpl;
import org.dlog.webapp.db.dao.SpanRowParameterSourceBuilder;
import org.dlog.webapp.db.validation.OwnCodePackageRowValidation;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.summerb.easycrud.scaffold.EasyCrudScaffold;
import org.summerb.validation.ValidationContextFactory;

/** Provides the row services and the DAO of the logs index tables. */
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
  OwnCodePackageRowService ownCodePackageRowService(
      ValidationContextFactory validationContextFactory) {
    return easyCrudScaffold.fromService(
        OwnCodePackageRowService.class,
        OwnCodePackageRowService.TERM,
        "own_code_packages",
        new OwnCodePackageRowValidation(validationContextFactory));
  }
}
