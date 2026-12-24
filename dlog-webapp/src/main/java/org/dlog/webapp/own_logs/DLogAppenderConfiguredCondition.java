package org.dlog.webapp.own_logs;

import org.dlog.client.appender.log4j2.DLogAppender;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Matches when the logging configuration of the application contains the DLog appender. The
 * appender publishes itself while that configuration is built, which happens before Spring
 * evaluates this condition.
 */
public class DLogAppenderConfiguredCondition implements Condition {

  @Override
  public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
    return DLogAppender.INSTANCE != null;
  }
}
