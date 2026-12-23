package org.dlog.client.code.aop;

/**
 * Specifies where an exception thrown by a {@link DLogTrace} method is logged. The proxy that wraps
 * the class of the method logs the exception by itself, and this mode says in which spans it does
 * so.
 */
public enum DLogExceptionLoggingMode {

  /**
   * Defers to another setting. On a {@link DLogTrace} method, the setting of {@link
   * EnableDLogAopBasedMethodsLogging#loggingMode()} is used, and on {@link
   * EnableDLogAopBasedMethodsLogging} itself, {@link #LOG_FIRST_OCCURRENCE} is used.
   */
  DEFAULT,

  /**
   * Is the recommended mode. The exception is logged and deduplicated, which means that it is
   * logged in the span of the innermost traced method that logs exceptions. The traced methods
   * above it pass the exception on without logging it. One record is written per exception, in the
   * span where the exception originated.
   */
  LOG_FIRST_OCCURRENCE,

  /**
   * The exception is not logged at all. A traced method leaves no record of its exception, and its
   * span shows as failed only if something else logs the exception in it, for example the method
   * itself or its caller.
   */
  DO_NOT_LOG,

  /**
   * Is not recommended. The exception is logged every time it is thrown, even when it is rethrown,
   * so that the same exception appears in the log several times. The exception is logged in the
   * span of every traced method that it passes through, that is, in the span of the method that
   * threw it and in the span of each traced method above it in the call. All of these spans show as
   * failed, and each of them contains the exception in full.
   */
  LOG_EVERY_OCCURRENCE
}
