package org.dlog.client.code.aop;

/**
 * Specifies what happens to an exception thrown by a {@link DLogTrace} method once the proxy that
 * wraps the method has dealt with its logging.
 */
public enum DLogExceptionHandling {

  /**
   * The exception is thrown on to the caller unchanged. The proxy logs it first, as {@link
   * DLogTrace#loggingMode()} says. This is the default.
   */
  RETHROW,

  /**
   * The exception is not thrown on. The call ends as if the method had returned, and the method
   * returns {@code null}. The caller learns of the exception only from its log record, which the
   * proxy writes as {@link DLogTrace#loggingMode()} and {@link DLogTrace#exceptionLogLevel()} say.
   * This mode suits a method whose exception must not stop the caller, for example one that sends a
   * notification.
   *
   * <p>The method has to return {@code void} or a reference type, because {@code null} is the only
   * value it can return in place of a result. When the method returns a primitive type, such as
   * {@code int}, the bean cannot be created, and the exception that fails the creation of the bean
   * names the method.
   */
  NO_THROW
}
