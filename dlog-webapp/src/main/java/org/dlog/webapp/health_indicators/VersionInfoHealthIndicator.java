package org.dlog.webapp.health_indicators;

import java.util.Arrays;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.core.env.Environment;

public class VersionInfoHealthIndicator implements HealthIndicator {
  private String commit;
  private String buildDateTime;
  private String activeProfiles;
  private String branch;

  public VersionInfoHealthIndicator(
      String branch, String commit, String buildDateTime, Environment env) {
    this.branch = branch;
    this.commit = commit;
    this.buildDateTime = buildDateTime;
    this.activeProfiles = Arrays.toString(env.getActiveProfiles());
  }

  @Override
  public Health health() {
    Health.Builder ret =
        Health.up()
            .withDetail("branch", branch)
            .withDetail("commit", commit)
            .withDetail("buildDateTime", buildDateTime)
            .withDetail("activeProfiles", activeProfiles);

    return ret.build();
  }
}
