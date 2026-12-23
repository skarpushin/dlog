package org.dlog.client.code.aop;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.context.annotation.Import;

/**
 * Enables the AOP-based logging of the methods that are annotated with {@link DLogTrace}. The
 * annotation registers a {@link DLogTraceBeanPostProcessor} in the context. It is placed on a
 * configuration class:
 *
 * <pre>
 * &#064;Configuration
 * &#064;EnableDLogAopBasedMethodsLogging
 * public class AppConfig {
 *   // ...
 * }
 * </pre>
 *
 * <p>When the annotation is placed on several configuration classes, the settings of the first one
 * to be processed are used.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Import(DLogAopBasedMethodsLoggingRegistrar.class)
public @interface EnableDLogAopBasedMethodsLogging {

  /**
   * Specifies the order of the {@link DLogTraceBeanPostProcessor} among Spring's post-processors
   * that proxy beans. The post-processor runs earlier when its order is lower.
   *
   * <p>The default value, {@link DLogTraceBeanPostProcessor#DEFAULT_ORDER}, places the
   * post-processor after Spring's own proxy creators ({@code @Transactional}, {@code @Cacheable},
   * aspects), so that the span wraps everything they do, including a transaction's commit. It also
   * places the post-processor before the post-processors that keep Spring's default order, among
   * them the one for {@code @Async}, so that those wrap the span instead.
   *
   * <p>When {@code @EnableAsync} is given an order that is lower than this order, this order has to
   * be lowered below it as well. Otherwise, {@code @Async} methods are traced on the calling
   * thread.
   */
  int order() default DLogTraceBeanPostProcessor.DEFAULT_ORDER;

  /**
   * Specifies where an exception thrown by a traced method is logged. Unlike {@link
   * DLogTrace#loggingMode()}, this setting applies to all traced methods.
   *
   * @see DLogExceptionLoggingMode
   * @see DLogTrace
   */
  DLogExceptionLoggingMode loggingMode() default DLogExceptionLoggingMode.DEFAULT;
}
