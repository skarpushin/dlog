package org.dlog.client.code.aop;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.Advisor;
import org.springframework.aop.framework.AbstractAdvisingBeanPostProcessor;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.core.Ordered;
import org.springframework.util.ClassUtils;

/**
 * Wraps every Spring bean that has a method annotated with {@link DLogTrace} in a proxy, so that a
 * call to the method runs in a DLog span. {@link DLogTrace} describes what happens to such a
 * method. A bean of a final or sealed class cannot be proxied; such a bean is left as it is, and
 * one warning per class is written to the log.
 *
 * <p>The post-processor is registered either by {@link EnableDLogAopBasedMethodsLogging} or as a
 * bean of its own. As for any {@code BeanPostProcessor}, the {@code @Bean} method that creates it
 * has to be {@code static}:
 *
 * <pre>
 * &#064;Bean
 * static DLogTraceBeanPostProcessor dLogTraceBeanPostProcessor() {
 *   return new DLogTraceBeanPostProcessor();
 * }
 * </pre>
 *
 * <p>A bean that is already proxied, for example by {@code @Transactional}, does not get a second
 * proxy. The advisor of this post-processor is added to the existing proxy as the first one in the
 * chain, so that whatever the other advice does runs inside the span.
 *
 * @author sergey.karpushin
 */
public class DLogTraceBeanPostProcessor extends AbstractAdvisingBeanPostProcessor {

  /**
   * Is the order that this post-processor has when {@link EnableDLogAopBasedMethodsLogging} does
   * not specify another one.
   *
   * @see EnableDLogAopBasedMethodsLogging#order()
   */
  public static final int DEFAULT_ORDER = Ordered.LOWEST_PRECEDENCE - 1;

  private static final Logger log = LoggerFactory.getLogger(DLogTraceBeanPostProcessor.class);

  /**
   * Holds the classes that were already reported as impossible to proxy, so that each class is
   * reported once.
   */
  private final Set<Class<?>> reported = ConcurrentHashMap.newKeySet();

  /**
   * Creates a post-processor that has the order {@link #DEFAULT_ORDER} and that uses the default
   * setting for a method whose {@link DLogTrace#loggingMode()} is {@link
   * DLogExceptionLoggingMode#DEFAULT}.
   */
  public DLogTraceBeanPostProcessor() {
    this(DEFAULT_ORDER, DLogExceptionLoggingMode.DEFAULT);
  }

  /**
   * Creates a post-processor that has the given order and that uses the given setting for a method
   * whose {@link DLogTrace#loggingMode()} is {@link DLogExceptionLoggingMode#DEFAULT}.
   *
   * @param order the order of the post-processor, which {@link
   *     EnableDLogAopBasedMethodsLogging#order()} explains
   * @param loggingMode the setting for those methods, which is the setting that {@link
   *     EnableDLogAopBasedMethodsLogging#loggingMode()} gives; it must not be {@code null}
   */
  public DLogTraceBeanPostProcessor(int order, DLogExceptionLoggingMode loggingMode) {
    this.advisor =
        new DefaultPointcutAdvisor(
            new TracedMethodsPointcut(), new DLogTraceInterceptor(loggingMode));
    // Proxies by subclass, as Spring Boot does by default: beans without interfaces can be traced
    setProxyTargetClass(true);
    // First in the chain (outermost), so that whatever other proxies do is logged in the span
    setBeforeExistingAdvisors(true);
    setOrder(order);
  }

  /**
   * Adds the advisor of this post-processor to a bean that has a {@link DLogTrace} method. The
   * advisor is not added when the bean is already a proxy that carries a {@link
   * DLogTraceInterceptor}. That is the case when the post-processor is registered twice, for
   * example by {@link EnableDLogAopBasedMethodsLogging} and by hand at the same time.
   *
   * @param bean the bean that may get the advisor; it may be {@code null}
   * @param beanName the name of the bean
   * @return the bean to use, either the given bean or a proxy of it
   */
  @Override
  public Object postProcessAfterInitialization(@Nullable Object bean, String beanName) {
    if (bean instanceof Advised advised) {
      for (Advisor existing : advised.getAdvisors()) {
        if (existing.getAdvice() instanceof DLogTraceInterceptor) {
          return bean;
        }
      }
    }
    return super.postProcessAfterInitialization(bean, beanName);
  }

  @Override
  protected boolean isEligible(Class<?> targetClass) {
    if (!super.isEligible(targetClass)) {
      return false;
    }
    if (canNotBeSubclassed(targetClass)) {
      // A proxy is a subclass: leave the bean as it is, as if its methods were not annotated
      report(targetClass);
      return false;
    }
    return true;
  }

  /**
   * Returns {@code true} for a class that has to be proxied by subclassing but cannot be
   * subclassed. Interfaces, {@link Proxy} classes and lambdas are proxied through their interfaces
   * instead, as Spring's {@code DefaultAopProxyFactory} does, so for them the method returns {@code
   * false}.
   */
  private static boolean canNotBeSubclassed(Class<?> targetClass) {
    Class<?> clazz = ClassUtils.getUserClass(targetClass);
    if (clazz.isInterface() || Proxy.isProxyClass(clazz) || ClassUtils.isLambdaClass(clazz)) {
      return false;
    }
    return Modifier.isFinal(clazz.getModifiers()) || clazz.isSealed();
  }

  private void report(Class<?> targetClass) {
    Class<?> clazz = ClassUtils.getUserClass(targetClass);
    if (reported.add(clazz)) {
      log.warn(
          "{} has methods with @DLogTrace but cannot be traced: proxies are subclasses, and the"
              + " class is {}",
          clazz.getName(),
          Modifier.isFinal(clazz.getModifiers()) ? "final" : "sealed");
    }
  }

  /** Matches the methods that carry {@link DLogTrace} and that a proxy is able to intercept. */
  private static class TracedMethodsPointcut extends StaticMethodMatcherPointcut {
    @Override
    public boolean matches(Method method, @Nullable Class<?> targetClass) {
      Method ownMethod = DLogTraceInterceptor.ownMethod(method, targetClass);
      return DLogTraceInterceptor.findTrace(ownMethod) != null;
    }
  }
}
