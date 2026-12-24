package org.dlog.webapp.own_logs;

import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.dlog.client.appender.log4j2.DLogAppender;
import org.dlog.webapp.logs_persister.PersistThreads;

/**
 * Keeps the log events of the threads which move log events through DLog out of the appender it is
 * added to. These are the threads which persist log events and the thread which delivers the events
 * of the appender to its sender. See {@link org.dlog.webapp.config.OwnLogsConfig} for the reason.
 */
public final class NoPersistThreadFilter extends AbstractFilter {

  @Override
  public Result filter(LogEvent event) {
    String threadName = event.getThreadName();
    if (threadName.startsWith(PersistThreads.NAME_PREFIX)
        || threadName.equals(DLogAppender.SENDER_THREAD_NAME)) {
      return Result.DENY;
    }
    return Result.NEUTRAL;
  }
}
