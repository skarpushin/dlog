package org.dlog.webapp.config;

import java.sql.Types;
import java.time.YearMonth;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.summerb.easycrud.config.EasyCrudConfigMySql;
import org.summerb.easycrud.dao.SqlTypeOverride;
import org.summerb.easycrud.dao.SqlTypeOverrides;
import org.summerb.easycrud.dao.SqlTypeOverridesDelegatingImpl;
import org.summerb.validation.ValidationContextConfig;

/**
 * Provides the common configuration used by the data layer.
 *
 * @author Sergey Karpushin
 */
@Configuration
@Profile("db-mariadb")
@Import(value = {ValidationContextConfig.class})
public class EasyCrudConfigMariaDB extends EasyCrudConfigMySql {

  @Bean
  protected SqlTypeOverrides sqlTypeOverrides() {
    return new SqlTypeOverridesDelegatingImpl(
        List.of(SqlTypeOverride.of(YearMonth.class, Types.VARCHAR, YearMonth::toString)));
  }
}
