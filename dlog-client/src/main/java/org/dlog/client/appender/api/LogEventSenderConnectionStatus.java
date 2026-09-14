package org.dlog.client.appender.api;

/**
 * Not all senders can cheaply test if connection is available. This interface should be implemented
 * only by those who can test this quick and cheap
 */
public interface LogEventSenderConnectionStatus {

  /**
   * @return true if destination is available and can receive log records
   */
  boolean isCanSend();
}
