package org.dlog.client.code.aop;

import com.google.common.base.Preconditions;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.LogSpan;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.annotation.AnnotatedElementUtils;

/**
 * Runs a method that carries {@link DLogTrace} in a span of its own. The interceptor is the advice
 * that {@link DLogTraceBeanPostProcessor} installs on a proxy, and {@link DLogTrace} describes what
 * happens to the method.
 */
public class DLogTraceInterceptor implements MethodInterceptor {

  /**
   * Holds the exceptions that the traced methods running on this thread have logged so far. The
   * exceptions have to be remembered beyond their own spans, because the span of the method that
   * threw an exception is already closed when the exception reaches the method that called it. The
   * value is set by the outermost of the traced methods that are running, and it is absent when
   * none of them is running.
   */
  private static final ThreadLocal<List<Throwable>> loggedOnThisThread = new ThreadLocal<>();

  private final DLogExceptionLoggingMode defaultLoggingMode;

  /**
   * Creates an interceptor that uses the default setting for a method whose {@link
   * DLogTrace#loggingMode()} is {@link DLogExceptionLoggingMode#DEFAULT}.
   */
  public DLogTraceInterceptor() {
    this(DLogExceptionLoggingMode.DEFAULT);
  }

  /**
   * Creates an interceptor that uses the given setting for a method whose {@link
   * DLogTrace#loggingMode()} is {@link DLogExceptionLoggingMode#DEFAULT}.
   *
   * @param defaultLoggingMode the setting for those methods, which is the setting that {@link
   *     EnableDLogAopBasedMethodsLogging#loggingMode()} gives; it must not be {@code null}
   */
  public DLogTraceInterceptor(DLogExceptionLoggingMode defaultLoggingMode) {
    Preconditions.checkNotNull(defaultLoggingMode, "defaultLoggingMode required");
    // The setting for all traced methods is applied as it is given on
    // @EnableDLogAopBasedMethodsLogging, where DEFAULT itself stands for the built-in default
    this.defaultLoggingMode =
        defaultLoggingMode == DLogExceptionLoggingMode.DEFAULT
            ? DLogExceptionLoggingMode.LOG_FIRST_OCCURRENCE
            : defaultLoggingMode;
  }

  @Override
  public Object invoke(MethodInvocation invocation) throws Throwable {
    Method ownMethod = ownMethod(invocation.getMethod(), targetClassOf(invocation));
    DLogTrace trace = findTrace(ownMethod);

    List<Throwable> logged = loggedOnThisThread.get();
    boolean outermost = logged == null;
    if (outermost) {
      loggedOnThisThread.set(logged = new ArrayList<>());
    }
    try {
      try (LogSpan ignored = DLogContextHolder.newSpan(actionName(ownMethod, trace))) {
        return proceedAndHandleException(invocation, ownMethod, trace, logged);
      }
    } finally {
      if (outermost) {
        loggedOnThisThread.remove();
      }
    }
  }

  /**
   * Calls the traced method and deals with the exception it throws as {@link DLogTrace} describes:
   * the exception is logged when the logging mode asks for it, and then it is either thrown on to
   * the caller or not thrown on at all.
   */
  private Object proceedAndHandleException(
      MethodInvocation invocation,
      Method ownMethod,
      @Nullable DLogTrace trace,
      List<Throwable> logged)
      throws Throwable {
    try {
      return invocation.proceed();
    } catch (Throwable exception) {
      // Logged here so that it carries the span
      if (isToBeLogged(loggingModeOf(trace), logged, exception)) {
        logException(
            ownMethod, actionName(ownMethod, trace), exceptionLogLevelOf(trace), exception);
        logged.add(exception);
      }
      if (exceptionHandlingOf(trace) == DLogExceptionHandling.RETHROW) {
        throw exception;
      }
      return null;
    }
  }

  private static boolean isToBeLogged(
      DLogExceptionLoggingMode loggingMode, List<Throwable> logged, Throwable exception) {
    if (loggingMode == DLogExceptionLoggingMode.DO_NOT_LOG) {
      return false;
    }
    if (loggingMode == DLogExceptionLoggingMode.LOG_FIRST_OCCURRENCE) {
      // A traced method below has logged it already, in its own span
      for (Throwable earlier : logged) {
        if (earlier == exception) {
          return false;
        }
      }
    }
    return true;
  }

  /**
   * Logs the exception in the current span at the given level. The record goes to the logger of the
   * class that declares the method.
   */
  private static void logException(
      Method ownMethod, String action, Level level, Throwable exception) {
    // Resolved on an exception only, which keeps it cheap: the logging backend caches its loggers
    Logger logger = LoggerFactory.getLogger(ownMethod.getDeclaringClass());
    // setCause: with Log4j2 as the SLF4J provider the fluent call drops a throwable passed as an
    // argument, and the record would carry no exception
    logger.atLevel(level).setCause(exception).log("Action '{}' failed", action);
  }

  private static String actionName(Method ownMethod, @Nullable DLogTrace trace) {
    String action = trace == null ? "" : trace.value();
    return action.isEmpty()
        ? ownMethod.getDeclaringClass().getSimpleName() + "." + ownMethod.getName()
        : action;
  }

  private DLogExceptionLoggingMode loggingModeOf(@Nullable DLogTrace trace) {
    if (trace == null || trace.loggingMode() == DLogExceptionLoggingMode.DEFAULT) {
      return defaultLoggingMode;
    }
    return trace.loggingMode();
  }

  /**
   * Returns the level of the exception record, which is {@link DLogTrace#exceptionLogLevel()} or
   * the default of that attribute for a method that carries no {@link DLogTrace}.
   */
  private static Level exceptionLogLevelOf(@Nullable DLogTrace trace) {
    return trace == null ? Level.WARN : trace.exceptionLogLevel();
  }

  /**
   * Returns the handling of an exception, which is {@link DLogTrace#exceptionHandling()} or the
   * default of that attribute for a method that carries no {@link DLogTrace}.
   */
  private static DLogExceptionHandling exceptionHandlingOf(@Nullable DLogTrace trace) {
    return trace == null ? DLogExceptionHandling.RETHROW : trace.exceptionHandling();
  }

  /**
   * Returns {@code true} when the traced method may swallow its exceptions, which is the case when
   * the method does not return a primitive type; {@link DLogExceptionHandling#NO_THROW} explains
   * why. A method that rethrows its exceptions may return anything.
   *
   * @param ownMethod the method as the class of the bean declares it, see {@link #ownMethod}
   * @param trace the {@link DLogTrace} annotation of that method
   */
  static boolean canSwallowExceptions(Method ownMethod, DLogTrace trace) {
    if (trace.exceptionHandling() == DLogExceptionHandling.RETHROW) {
      return true;
    }
    Class<?> returnType = ownMethod.getReturnType();
    return returnType == void.class || !returnType.isPrimitive();
  }

  /**
   * Returns the method as the class of the bean declares it, not as a proxy or an interface
   * declares it. When the bean is a {@link Proxy} itself, the method is returned as given, which is
   * a method of an interface.
   *
   * @param method the method that the proxy is asked to call, which can be a method of an interface
   *     or of a base class
   * @param targetClass the class of the bean, or {@code null} when the given method is already a
   *     method of that class
   */
  static Method ownMethod(Method method, @Nullable Class<?> targetClass) {
    // The class of a JDK proxy declares the methods of its interfaces as final, and a final method
    // cannot be traced: the method of the interface is the one to go by
    return targetClass != null && Proxy.isProxyClass(targetClass)
        ? method
        : AopUtils.getMostSpecificMethod(method, targetClass);
  }

  /**
   * Returns the class of the proxied bean, not the class of the proxy, or {@code null} when the
   * invocation has no target.
   */
  @Nullable
  private static Class<?> targetClassOf(MethodInvocation invocation) {
    Object proxy = invocation.getThis();
    return proxy == null ? null : AopUtils.getTargetClass(proxy);
  }

  /**
   * Returns the {@link DLogTrace} annotation of a method as the class of the bean declares it, or
   * {@code null} when the method cannot be traced. A method cannot be traced when it does not carry
   * the annotation or when a proxy cannot intercept it. {@link DLogTrace} describes where the
   * annotation is looked up and which methods a proxy cannot intercept.
   *
   * @param ownMethod the method as the class of the bean declares it, see {@link #ownMethod}
   * @return the annotation, or {@code null} when the method cannot be traced
   */
  @Nullable
  static DLogTrace findTrace(Method ownMethod) {
    return isTraceable(ownMethod)
        ? AnnotatedElementUtils.findMergedAnnotation(ownMethod, DLogTrace.class)
        : null;
  }

  private static boolean isTraceable(Method method) {
    int modifiers = method.getModifiers();
    return !Modifier.isPrivate(modifiers)
        && !Modifier.isStatic(modifiers)
        && !Modifier.isFinal(modifiers);
  }
}
