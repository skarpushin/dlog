package org.dlog.webapp.config;

import java.sql.Types;
import java.time.YearMonth;
import java.util.List;
import org.dlog.webapp.easy_crud.QueryToSqlPostgresExImpl;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.summerb.easycrud.dao.SqlTypeOverride;
import org.summerb.easycrud.dao.SqlTypeOverrides;
import org.summerb.easycrud.dao.SqlTypeOverridesDelegatingImpl;
import org.summerb.easycrud.sql_builder.QueryToSql;
import org.summerb.validation.ValidationContextConfig;

@Configuration
@Profile("db-postgresql")
@Import(value = {ValidationContextConfig.class})
public class EasyCrudConfigPostgres extends org.summerb.easycrud.config.EasyCrudConfigPostgres {

  @Bean
  protected SqlTypeOverrides sqlTypeOverrides() {
    return new SqlTypeOverridesDelegatingImpl(
        List.of(SqlTypeOverride.of(YearMonth.class, Types.VARCHAR, YearMonth::toString)));
  }

  @Bean
  @Override
  protected QueryToSql queryToNativeSqlCompiler(SqlTypeOverrides sqlTypeOverrides) {
    return new QueryToSqlPostgresExImpl(sqlTypeOverrides);
  }
}
