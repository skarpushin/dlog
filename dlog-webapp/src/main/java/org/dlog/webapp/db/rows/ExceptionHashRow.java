package org.dlog.webapp.db.rows;

import org.summerb.easycrud.row.HasAutoincrementId;

/** Represents an exception type which clubs together the occurrences whose stack traces match. */
public class ExceptionHashRow implements HasAutoincrementId {
  private Long id;

  /** Holds the hash which is calculated from the full stack trace without messages. */
  private String exceptionHash;

  /** Holds an example of the stack trace for such a hash, with messages. */
  private String stackTraceExample;

  /**
   * Holds the same stack trace example reduced to the frames of the own code packages, with
   * messages. It is empty for exceptions registered before own code packages were introduced and
   * for exceptions whose stack trace has no own code frames.
   */
  private String filteredStackTraceExample;

  /**
   * Holds an example of the whole message chain for such a hash (all messages from all exceptions
   * in the chain).
   */
  private String messageChainExample;

  /** Holds the timestamp in UTC milliseconds when this exception was last seen. */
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
