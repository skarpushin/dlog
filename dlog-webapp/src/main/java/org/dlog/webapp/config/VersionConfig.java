package org.dlog.webapp.config;

import org.dlog.webapp.health_indicators.VersionInfoHealthIndicator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;
import org.springframework.core.env.Environment;

@Configuration
@PropertySource(value = "classpath:/git.properties")
public class VersionConfig {
  @Bean
  VersionInfoHealthIndicator versionInfoHealthIndicator(
      @Value("${git.branch}") String branch,
      @Value("${git.commit.id.abbrev}") String commit,
      @Value("${git.build.time}") String buildDateTime,
      Environment environment) {
    return new VersionInfoHealthIndicator(branch, commit, buildDateTime, environment);
  }
}
