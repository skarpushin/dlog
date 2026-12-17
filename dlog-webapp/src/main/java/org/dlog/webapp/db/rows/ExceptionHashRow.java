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
   * The same stack trace example reduced to the frames of the own code packages, with messages.
   * Empty for exceptions registered before own code packages were introduced and for exceptions
   * whose stack trace has no own code frames.
   */
  private String filteredStackTraceExample;

  /**
   * An example of the whole message chain for such hash (all messages from all exceptions in a
   * chain)
   */
  private String messageChainExample;

  /** A timestamp in UTC millis as to when this exception was last seen */
  private long lastSeenAt;

  public String getStackTraceExample() {
    return stackTraceExample;
  }

  public void setStackTraceExample(String stackTraceExample) {
    this.stackTraceExample = stackTraceExample;
  }

  public String getFilteredStackTraceExample() {
    return filteredStackTraceExample;
  }

  public void setFilteredStackTraceExample(String filteredStackTraceExample) {
    this.filteredStackTraceExample = filteredStackTraceExample;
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
