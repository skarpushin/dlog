package org.dlog.client.code.aop;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.LogSpan;
import org.slf4j.event.Level;

/**
 * Marks a method so that every call to it runs in a DLog {@link LogSpan} of its own. The action
 * name of the span is given by {@link #value()}. The span is opened right before the method runs
 * and is closed as soon as the method returns or throws, so everything that the method logs is
 * recorded in that span. The span is created by {@link DLogContextHolder#newSpan(String)}, so it is
 * nested in the span that is current when the method is called, and it is a root span when there is
 * no current span.
 *
 * <p>If the method throws an exception, the exception is logged in the span, so that the span shows
 * as failed. {@link DLogExceptionLoggingMode} determines in which spans of a failing call the
 * exception is logged, {@link #exceptionLogLevel()} determines the level of the record, and {@link
 * #exceptionHandling()} determines whether the exception is thrown on to the caller. The record is
 * written under the logger of the class that declares the method.
 *
 * <p>Tracing is proxy-based, just like {@code @Transactional} or {@code @Async}, and it has to be
 * enabled with {@link EnableDLogAopBasedMethodsLogging} or by registering a {@link
 * DLogTraceBeanPostProcessor} bean. Because it is proxy-based, it has the following limitations:
 *
 * <ul>
 *   <li>Only methods of Spring beans are traced, and only when they are called through the bean. A
 *       call that goes through {@code this} from within the same class is not traced.
 *   <li>Private, static and final methods cannot be traced, and neither can any method of a final
 *       or sealed class.
 *   <li>A method that returns a {@code CompletableFuture}, {@code Mono}, {@code Flux} or another
 *       asynchronous result is traced only up to the moment it returns, not until the asynchronous
 *       work completes. For such a method, the span has to be opened where the asynchronous work
 *       runs, for example with {@link DLogContextHolder#nestedSpanRunner()}. An {@code @Async}
 *       method is traced where it runs, that is, on the executor's thread.
 * </ul>
 *
 * <p>The annotation is looked up on the method of the class first. If the method does not carry it,
 * it is looked up on the method that it overrides, in a base class or in an interface. An override
 * is therefore traced even when it does not repeat the annotation, and the annotation can be placed
 * either on the implementation method or on the interface method. An annotation that is composed of
 * {@code @DLogTrace} is recognized as well.
 */
@Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface DLogTrace {
  /**
   * Specifies the action name of the span. When it is empty, the action name is the simple name of
   * the class that declares the method, followed by a dot and the name of the method, for example
   * {@code OrderService.processOrder}.
   */
  String value() default "";

  /**
   * Selects one of the {@link DLogExceptionLoggingMode} modes for this method.
   *
   * @see DLogExceptionLoggingMode
   * @see EnableDLogAopBasedMethodsLogging
   */
  DLogExceptionLoggingMode loggingMode() default DLogExceptionLoggingMode.DEFAULT;

  /**
   * Selects the {@link org.slf4j.event.Level} of the record that reports an exception thrown by the
   * method.
   */
  Level exceptionLogLevel() default Level.WARN;

  /**
   * Selects one of the {@link DLogExceptionHandling} modes for this method.
   *
   * @see DLogExceptionHandling
   */
  DLogExceptionHandling exceptionHandling() default DLogExceptionHandling.RETHROW;
}
