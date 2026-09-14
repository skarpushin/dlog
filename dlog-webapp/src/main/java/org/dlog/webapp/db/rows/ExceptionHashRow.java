package org.dlog.webapp.db.rows;

import org.summerb.easycrud.row.HasAutoincrementId;

/**
 * This represents an exception "type". If the exception stack trace matches, then their occurrences
 * will be clubbed together in such a table row
 */
public class ExceptionHashRow implements HasAutoincrementId {
  private Long id;

  /** Hash is calculated based on the full stack trace WITHOUT messages */
  private String exceptionHash;

  /** An example of the stack trace for such hash - with messages */
  private String stackTraceExample;

  /**
   * An example of the whole message chain for such hash (all messages from all exceptions in a
   * chain)
   */
  private String messageChainExample;

  /** A timestamp in UTC millis as to when this exception was last seen */
  private long lastSeenAt;

  /**
   * Admin can set a flag to ignore such an exception in case it is not something that represents
   * and error that needed to be fixed
   */
  private boolean snoozeAlerts;

  public String getStackTraceExample() {
    return stackTraceExample;
  }

  public void setStackTraceExample(String stackTraceExample) {
    this.stackTraceExample = stackTraceExample;
  }

  public long getLastSeenAt() {
    return lastSeenAt;
  }

  public void setLastSeenAt(long lastSeenAt) {
    this.lastSeenAt = lastSeenAt;
  }

  public String getMessageChainExample() {
    return messageChainExample;
  }

  public void setMessageChainExample(String messageChainExample) {
    this.messageChainExample = messageChainExample;
  }

  public boolean isSnoozeAlerts() {
    return snoozeAlerts;
  }

  public void setSnoozeAlerts(boolean snoozeAlerts) {
    this.snoozeAlerts = snoozeAlerts;
  }

  public String getExceptionHash() {
    return exceptionHash;
  }

  public void setExceptionHash(String exceptionHash) {
    this.exceptionHash = exceptionHash;
  }

  @Override
  public Long getId() {
    return id;
  }

  @Override
  public void setId(Long id) {
    this.id = id;
  }
}
