package org.dlog.client.code.aop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.aopalliance.intercept.MethodInterceptor;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.DLogContextKeys;
import org.dlog.client.code.api.LogSpan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.aop.Advisor;
import org.springframework.aop.framework.AbstractAdvisingBeanPostProcessor;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.AsyncResult;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * Verifies {@link DLogTraceBeanPostProcessor} on real Spring beans. The tests start a small Spring
 * context with traced beans and check the span that the beans run in, the log records that result,
 * or the proxy that the post-processor creates.
 */
class DLogTraceBeanPostProcessorTest {

  /**
   * Holds what a traced bean saw while it was running. The field is static because a CGLIB proxy
   * has its own, uninitialized copies of the bean's fields, so state that is recorded on the bean
   * itself is not reachable through the proxy.
   */
  private static final AtomicReference<LogSpan> spanInside = new AtomicReference<>();

  private static final AtomicReference<String> actionInside = new AtomicReference<>();
  private static final AtomicReference<String> threadInside = new AtomicReference<>();

  /**
   * Holds the loggers and appenders that the running test has attached, so that {@link #cleanup()}
   * can detach them again.
   */
  private final List<Watch> watches = new ArrayList<>();

  @BeforeEach
  void resetCaptured() {
    spanInside.set(null);
    actionInside.set(null);
    threadInside.set(null);
    EarlierPostProcessor.spanCurrentWhenInvoked.set(false);
  }

  @AfterEach
  void cleanup() {
    for (Watch watch : watches) {
      watch.logger().detachAppender(watch.appender());
      watch.appender().stop();
    }
    watches.clear();
    for (String key :
        List.of(
            DLogContextKeys.DLOG_TRACE_ID,
            DLogContextKeys.DLOG_SPAN_ID,
            DLogContextKeys.DLOG_PARENT_SPAN_ID,
            DLogContextKeys.DLOG_ACTION,
            DLogContextKeys.DLOG_IP,
            DLogContextKeys.DLOG_USER,
            DLogContextKeys.DLOG_TENANT_ID)) {
      MDC.remove(key);
    }
  }

  @Test
  void annotatedMethodRunsInAChildSpanNamedByTheAnnotation() {
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingEnabled.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      OrderService service = context.getBean(OrderService.class);

      String ret = service.processOrder(42);

      assertEquals("order-42", ret);
      // a child of the current span, carrying the action name
      assertNotNull(spanInside.get(), "a span must be current inside the method");
      assertEquals(outer.getTraceId(), spanInside.get().getTraceId());
      assertEquals(outer.getSpanId(), spanInside.get().getParentSpanId());
      assertEquals("process order", actionInside.get());
      // the outer span is current again, with its own action restored
      assertSame(outer, DLogContextHolder.get());
      assertEquals("outer", MDC.get(DLogContextKeys.DLOG_ACTION));
    }
    assertNothingLeftOpen();
  }

  @Test
  void annotatedMethodOutsideOfAnySpanRunsInARootSpan() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      assertNull(DLogContextHolder.getIfPresent());

      context.getBean(Greeter.class).greet();

      assertNotNull(spanInside.get(), "a span must be current inside the method");
      assertNull(spanInside.get().getParentSpanId(), "root span has no parent");
      assertEquals(spanInside.get().getTraceId(), spanInside.get().getSpanId());
      assertEquals("greet", actionInside.get());
    }
    assertNothingLeftOpen();
  }

  @Test
  void annotationOnImplementationWinsOverTheOneOnInterface() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      context.getBean(Pricer.class).price();

      assertEquals("from the implementation", actionInside.get());
    }
  }

  @Test
  void emptyActionNameDefaultsToTheMethodName() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      context.getBean(ReportService.class).generate();

      assertEquals("ReportService.generate", actionInside.get());
    }
  }

  @Test
  void annotationIsInheritedByAnOverrideThatDoesNotRepeatIt() {
    List<ILoggingEvent> logged = watchLogsOf(EagerReader.class);
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingEnabled.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      // the annotation is on BaseReader.load(), the override carries none
      EagerReader reader = context.getBean(EagerReader.class);
      IllegalStateException thrown = assertThrows(IllegalStateException.class, reader::load);

      // traced under the annotation's action name, as a child of the current span
      assertEquals("load", actionInside.get());
      assertEquals(outer.getSpanId(), spanInside.get().getParentSpanId());
      // the exception is logged under the class that declares the method actually called
      assertEquals(1, logged.size());
      assertEquals(EagerReader.class.getName(), logged.get(0).getLoggerName());
      assertLoggedInSpan(logged.get(0), outer, "load", thrown);
    }
    assertNothingLeftOpen();
  }

  @Test
  void annotationComposedOfDLogTraceCounts() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      context.getBean(ComposedService.class).run();

      assertEquals("composed", actionInside.get());
    }
  }

  @Test
  void exceptionIsLoggedInTheMethodSpanAtWarnAndThrownOn() {
    List<ILoggingEvent> logged = watchLogsOf(OrderService.class);
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingEnabled.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      OrderService service = context.getBean(OrderService.class);
      IllegalStateException exception = new IllegalStateException("boom");

      IllegalStateException thrown =
          assertThrows(IllegalStateException.class, () -> service.fail(exception));

      assertSame(exception, thrown);
      assertEquals(1, logged.size());
      assertEquals(Level.WARN, logged.get(0).getLevel());
      // under the logger of the class the method is declared in
      assertEquals(OrderService.class.getName(), logged.get(0).getLoggerName());
      // logged in the method's own span: same trace, child span, its action name
      assertLoggedInSpan(logged.get(0), outer, "fail", exception);
      assertSame(outer, DLogContextHolder.get());
      assertEquals("outer", MDC.get(DLogContextKeys.DLOG_ACTION));
    }
    assertNothingLeftOpen();
  }

  @Test
  void checkedExceptionIsLoggedAndThrownOnToo() {
    List<ILoggingEvent> logged = watchLogsOf(OrderService.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      OrderService service = context.getBean(OrderService.class);

      IOException thrown = assertThrows(IOException.class, service::read);

      assertEquals(1, logged.size());
      assertEquals(Level.WARN, logged.get(0).getLevel());
      assertEquals(thrown.getClass().getName(), logged.get(0).getThrowableProxy().getClassName());
      // no span was current: the exception landed in a root span of the method's own
      assertEquals(
          logged.get(0).getMDCPropertyMap().get(DLogContextKeys.DLOG_TRACE_ID),
          logged.get(0).getMDCPropertyMap().get(DLogContextKeys.DLOG_SPAN_ID));
      assertEquals("read", logged.get(0).getMDCPropertyMap().get(DLogContextKeys.DLOG_ACTION));
    }
    assertNothingLeftOpen();
  }

  @Test
  void exceptionIsLoggedUnderTheClassTheMethodIsDeclaredIn() {
    // the method is inherited: it belongs to the base class, not to the bean's own one
    List<ILoggingEvent> logged = watchLogsOf(BaseReader.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      FileBackedReader reader = context.getBean(FileBackedReader.class);

      assertThrows(IllegalStateException.class, reader::load);

      assertEquals(1, logged.size());
      assertEquals(BaseReader.class.getName(), logged.get(0).getLoggerName());
    }
    assertNothingLeftOpen();
  }

  @Test
  void exceptionIsLoggedUnderTheImplementingClassNotTheInterface() {
    List<ILoggingEvent> logged = watchLogsOf(AngryGreeter.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {

      assertThrows(
          IllegalStateException.class, () -> context.getBean(ThrowingGreeter.class).greet());

      assertEquals(1, logged.size());
      assertEquals(AngryGreeter.class.getName(), logged.get(0).getLoggerName());
    }
    assertNothingLeftOpen();
  }

  // ---- where an exception is logged -------------------------------------------------------------

  @Test
  void byDefaultAnExceptionIsLoggedOnceWhereItOriginated() {
    List<ILoggingEvent> logged = watchLogsOf(Repo.class, Service.class, Controller.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      IllegalStateException thrown =
          assertThrows(IllegalStateException.class, () -> context.getBean(Controller.class).post());

      // the two methods above pass the exception on without logging it
      assertEquals(List.of("repo.save"), actionsOf(logged));
      assertEquals(thrown.getClass().getName(), logged.get(0).getThrowableProxy().getClassName());
    }
    assertNothingLeftOpen();
  }

  @Test
  void firstOccurrenceModeLogsAnExceptionOnceWhereItOriginated() {
    List<ILoggingEvent> logged = watchLogsOf(Repo.class, Service.class, Controller.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingFirstOccurrence.class)) {
      assertThrows(IllegalStateException.class, () -> context.getBean(Controller.class).post());

      // the two above pass the exception on without logging it
      assertEquals(List.of("repo.save"), actionsOf(logged));
    }
    assertNothingLeftOpen();
  }

  @Test
  void everyOccurrenceModeLogsTheExceptionInEverySpanItPasses() {
    List<ILoggingEvent> logged = watchLogsOf(Repo.class, Service.class, Controller.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEveryOccurrence.class)) {
      IllegalStateException thrown =
          assertThrows(IllegalStateException.class, () -> context.getBean(Controller.class).post());

      // controller -> service -> repo: three spans failed, each with the same exception
      assertEquals(List.of("repo.save", "service.save", "controller.post"), actionsOf(logged));
      for (ILoggingEvent event : logged) {
        assertEquals(thrown.getClass().getName(), event.getThrowableProxy().getClassName());
      }
      // each in a span of its own
      assertEquals(3, Set.copyOf(spanIdsOf(logged)).size());
    }
    assertNothingLeftOpen();
  }

  @Test
  void doNotLogModeLogsNothing() {
    List<ILoggingEvent> logged = watchLogsOf(Repo.class, Service.class, Controller.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingDoNotLog.class)) {
      assertThrows(IllegalStateException.class, () -> context.getBean(Controller.class).post());

      assertTrue(logged.isEmpty());
    }
    assertNothingLeftOpen();
  }

  @Test
  void methodModeReplacesTheGlobalOne() {
    List<ILoggingEvent> onDefault = watchLogsOf(Caller.class, Quiet.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      // Quiet does not log its exceptions: its caller is the one to log them
      assertThrows(IllegalArgumentException.class, () -> context.getBean(Caller.class).call());

      assertEquals(List.of("caller"), actionsOf(onDefault));
    }
    assertNothingLeftOpen();

    List<ILoggingEvent> onDoNotLog = watchLogsOf(Loud.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingDoNotLog.class)) {
      // nothing is logged by this setting, but the exceptions of Loud are
      assertThrows(IllegalStateException.class, () -> context.getBean(Loud.class).charge());

      assertEquals(List.of("charge"), actionsOf(onDoNotLog));
    }
    assertNothingLeftOpen();
  }

  @Test
  void exceptionWrappedByATracedMethodIsLoggedAgainByIt() {
    List<ILoggingEvent> logged = watchLogsOf(Repo.class, WrappingService.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      assertThrows(
          IllegalStateException.class, () -> context.getBean(WrappingService.class).callRepo());

      // the wrapper is another exception, not one that a traced method below has logged already
      assertEquals(List.of("repo.save", "wrapping"), actionsOf(logged));
      assertEquals("db down", logged.get(0).getThrowableProxy().getMessage());
      assertEquals("cannot save", logged.get(1).getThrowableProxy().getMessage());
      assertEquals("db down", logged.get(1).getThrowableProxy().getCause().getMessage());
    }
    assertNothingLeftOpen();
  }

  @Test
  void exceptionIsLoggedAgainWhenALaterCallThrowsItAgain() {
    List<ILoggingEvent> logged = watchLogsOf(OrderService.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      OrderService service = context.getBean(OrderService.class);
      IllegalStateException exception = new IllegalStateException("boom");

      assertThrows(IllegalStateException.class, () -> service.fail(exception));
      assertThrows(IllegalStateException.class, () -> service.fail(exception));

      // what was logged is forgotten once the outermost traced method is left: once per call
      assertEquals(List.of("fail", "fail"), actionsOf(logged));
    }
    assertNothingLeftOpen();
  }

  // ---- the level of the record and what happens to the exception
  // ---------------------------------

  @Test
  void exceptionLogLevelFromTheAnnotationReplacesTheDefaultWarn() {
    // GIVEN
    List<ILoggingEvent> logged = watchLogsOf(Stock.class);
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingEnabled.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      Stock stock = context.getBean(Stock.class);

      // WHEN
      IllegalStateException thrown =
          assertThrows(IllegalStateException.class, () -> stock.reserve(7));

      // THEN: reported at ERROR instead of WARN, and thrown on to the caller as before
      assertEquals("reservation lost", thrown.getMessage());
      assertEquals(List.of(Level.ERROR), levelsOf(logged));
      assertEquals(Stock.class.getName(), logged.get(0).getLoggerName());
      assertLoggedInSpan(logged.get(0), outer, "reserve", thrown);
      assertSame(outer, DLogContextHolder.get());
    }
    assertNothingLeftOpen();
  }

  @Test
  void noThrowModeReportsTheExceptionAndEndsTheCallWithoutIt() {
    // GIVEN
    List<ILoggingEvent> logged = watchLogsOf(Notifier.class);
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingEnabled.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      Notifier notifier = context.getBean(Notifier.class);

      // WHEN
      String ret = notifier.send(7);

      // THEN: the method ran in a span of its own and returned null, its exception being reported
      // as the default settings say and thrown on to nobody
      assertNull(ret);
      assertNotNull(spanInside.get(), "a span must be current inside the method");
      assertEquals(outer.getSpanId(), spanInside.get().getParentSpanId());
      assertEquals("send email", actionInside.get());
      assertEquals(List.of(Level.WARN), levelsOf(logged));
      assertEquals(Notifier.class.getName(), logged.get(0).getLoggerName());
      assertEquals("mail server down", logged.get(0).getThrowableProxy().getMessage());
      assertSame(outer, DLogContextHolder.get());
    }
    assertNothingLeftOpen();
  }

  @Test
  void noThrowModeSwallowsACheckedExceptionDeclaredByAnInterface() throws IOException {
    // GIVEN: the record goes to the logger of the class that implements the interface
    List<ILoggingEvent> logged = watchLogsOf(FlakyBlobReader.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      // WHEN: the interface declares the exception, so a caller has to be prepared to catch it
      String ret = context.getBean(FlakyBlobReader.class).read();

      // THEN
      assertNull(ret);
      assertEquals(List.of(Level.WARN), levelsOf(logged));
      assertEquals(FlakyBlobReader.class.getName(), logged.get(0).getLoggerName());
    }
    assertNothingLeftOpen();
  }

  @Test
  void noThrowModeLeavesTheLoggingToTheMode() {
    // GIVEN
    List<ILoggingEvent> logged = watchLogsOf(Repo.class, BestEffortService.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      // WHEN: a traced method that swallows exceptions calls one that throws them
      String ret = context.getBean(BestEffortService.class).callRepo();

      // THEN: the exception is logged once, where it originated, and the caller gets a result
      assertNull(ret);
      assertEquals(List.of("repo.save"), actionsOf(logged));
    }
    assertNothingLeftOpen();
  }

  @Test
  void primitiveReturnTypeIsFineWhenExceptionsAreRethrown() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      assertEquals(5L, context.getBean(Meter.class).measure());
      assertEquals("measure", actionInside.get());
    }
    assertNothingLeftOpen();
  }

  @Test
  void noThrowOnAMethodThatReturnsAPrimitiveTypeFailsTheContext() {
    // WHEN
    BeanCreationException thrown =
        assertThrows(
            BeanCreationException.class,
            () ->
                new AnnotationConfigApplicationContext(TracingWithNoThrowOnPrimitiveReturn.class));

    // THEN: naming the setting, the method and the reason
    Throwable cause = thrown.getMostSpecificCause();
    assertEquals(IllegalStateException.class, cause.getClass());
    assertTrue(cause.getMessage().contains("NO_THROW"), cause.getMessage());
    assertTrue(
        cause.getMessage().contains(Counter.class.getName() + ".count()"), cause.getMessage());
  }

  @Test
  void noThrowOnAPrimitiveReturnTypeIsAlsoFoundOnTheInterfaceOfAJdkProxyBean() {
    // WHEN
    BeanCreationException thrown =
        assertThrows(
            BeanCreationException.class,
            () ->
                new AnnotationConfigApplicationContext(
                    TracingWithNoThrowOnPrimitiveReturnOfJdkProxy.class));

    // THEN
    Throwable cause = thrown.getMostSpecificCause();
    assertEquals(IllegalStateException.class, cause.getClass());
    assertTrue(cause.getMessage().contains(Sizer.class.getName() + ".size()"), cause.getMessage());
  }

  @Test
  void onSeveralConfigurationClassesTheFirstOneProvidesTheSettings() {
    List<ILoggingEvent> logged = watchLogsOf(Repo.class, Service.class, Controller.class);
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.register(TracingDoNotLog.class);
      context.register(TracingFirstOccurrence.class);
      context.refresh();
      assertThrows(IllegalStateException.class, () -> context.getBean(Controller.class).post());

      // the first one's: nothing logged
      assertTrue(logged.isEmpty());
    }
    assertNothingLeftOpen();
  }

  // ---- the post-processor itself ---------------------------------------------------------------

  @Test
  void callFromWithinTheSameClassIsNotTraced() {
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingEnabled.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      OrderService service = context.getBean(OrderService.class);

      // goes via "this", not via the proxy
      String ret = service.callFromWithin(7);

      assertEquals("order-7", ret);
      assertSameSpan(outer, spanInside.get());
      assertEquals("outer", actionInside.get());
      assertSame(outer, DLogContextHolder.get());
    }
    assertNothingLeftOpen();
  }

  @Test
  void beanWithoutTracedMethodsIsNotProxied() {
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingEnabled.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      PlainService service = context.getBean(PlainService.class);

      assertFalse(AopUtils.isAopProxy(service));
      assertEquals("pong", service.ping());
      assertSameSpan(outer, spanInside.get());
      assertEquals("outer", actionInside.get());
    }
  }

  @Test
  void annotationOnAFinalMethodHasNoEffect() {
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingEnabled.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      OnlyFinalTraced service = context.getBean(OnlyFinalTraced.class);

      // a final method cannot be intercepted, so there is no point in proxying the bean at all
      assertFalse(AopUtils.isAopProxy(service));
      assertEquals("fixed", service.fixed());
      assertSameSpan(outer, spanInside.get());
      assertEquals("outer", actionInside.get());
    }
  }

  @Test
  void annotationOnAPrivateOrStaticMethodHasNoEffect() {
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingEnabled.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      OnlyPrivateOrStaticTraced service = context.getBean(OnlyPrivateOrStaticTraced.class);

      // a proxy intercepts neither, so there is no point in proxying the bean at all
      assertFalse(AopUtils.isAopProxy(service));
      assertEquals("hidden", service.callHidden());
      assertSameSpan(outer, spanInside.get());
      assertEquals("outer", actionInside.get());
      assertEquals("static", OnlyPrivateOrStaticTraced.staticTraced());
      assertSameSpan(outer, spanInside.get());
      assertEquals("outer", actionInside.get());
    }
  }

  @Test
  void lambdaBeanIsTracedThroughItsInterface() {
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingALambda.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      Greeter greeter = context.getBean(Greeter.class);

      // a lambda's class cannot be subclassed: the proxy implements the interface instead
      assertTrue(AopUtils.isJdkDynamicProxy(greeter));
      assertEquals("hi", greeter.greet());
      assertEquals("greet", actionInside.get());
      assertEquals(outer.getSpanId(), spanInside.get().getParentSpanId());
    }
    assertNothingLeftOpen();
  }

  @Test
  void jdkProxyBeanIsTracedThroughItsInterface() {
    List<ILoggingEvent> logged = watchLogsOf(ThrowingGreeter.class);
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingJdkProxies.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      Greeter greeter = context.getBean(Greeter.class);

      // a JDK proxy has a final class, which cannot be subclassed: the proxy is made through the
      // interface
      assertTrue(AopUtils.isJdkDynamicProxy(greeter));
      assertEquals("hi", greeter.greet());
      assertEquals("greet", actionInside.get());
      assertEquals(outer.getSpanId(), spanInside.get().getParentSpanId());

      // the annotation is read off the interface's method: it names the span and the logger
      IllegalStateException thrown =
          assertThrows(
              IllegalStateException.class, () -> context.getBean(ThrowingGreeter.class).greet());

      assertEquals(1, logged.size());
      assertEquals(ThrowingGreeter.class.getName(), logged.get(0).getLoggerName());
      assertLoggedInSpan(logged.get(0), outer, "greet", thrown);
    }
    assertNothingLeftOpen();
  }

  @Test
  void beanOfAFinalOrSealedClassIsLeftAsIsAndReported() {
    List<ILoggingEvent> reported = watchLogsOf(DLogTraceBeanPostProcessor.class);
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingUnproxyable.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      FinalService finalService = context.getBean("finalService", FinalService.class);
      FinalService finalServiceAgain = context.getBean("finalServiceAgain", FinalService.class);
      SealedService sealedService = context.getBean(SealedService.class);

      // proxying them would have failed the context: they run as they are, in the caller's span
      assertFalse(AopUtils.isAopProxy(finalService));
      assertFalse(AopUtils.isAopProxy(finalServiceAgain));
      assertFalse(AopUtils.isAopProxy(sealedService));
      assertEquals("x", finalService.go());
      assertSameSpan(outer, spanInside.get());
      assertEquals("x", sealedService.go());
      assertSameSpan(outer, spanInside.get());

      // reported once per class, not once per bean, and saying why
      assertEquals(2, reported.size());
      String finalServiceName = FinalService.class.getName();
      String sealedServiceName = SealedService.class.getName();
      assertTrue(
          reported.stream()
              .map(ILoggingEvent::getFormattedMessage)
              .anyMatch(
                  message -> message.contains(finalServiceName) && message.endsWith("final")));
      assertTrue(
          reported.stream()
              .map(ILoggingEvent::getFormattedMessage)
              .anyMatch(
                  message ->
                      message.contains(sealedServiceName)
                          && message.endsWith("the class is sealed")));
    }
    assertNothingLeftOpen();
  }

  @Test
  void registeredTwiceATracedBeanIsNotGivenASecondAdvisor() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingRegisteredTwice.class)) {
      // by the annotation and by hand
      assertEquals(2, context.getBeanNamesForType(DLogTraceBeanPostProcessor.class).length);

      List<String> advisors = adviceOf(context.getBean(Greeter.class));

      // each advisor is a span: with two, every call would run in two identical ones
      assertEquals(List.of("DLogTraceInterceptor"), advisors);
    }
  }

  @Test
  void orderComesFromTheEnableAnnotation() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingEnabled.class)) {
      assertEquals(
          DLogTraceBeanPostProcessor.DEFAULT_ORDER,
          context.getBean(DLogTraceBeanPostProcessor.class).getOrder());
    }
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingOrderedFirst.class)) {
      assertEquals(5, context.getBean(DLogTraceBeanPostProcessor.class).getOrder());
    }
  }

  @Test
  void spanWrapsAroundTheProxyThatExistedAlready() {
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingBehindAnotherProxy.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      OrderService service = context.getBean(OrderService.class);

      service.processOrder(1);

      // not a proxy of a proxy: the one proxy carries both advisors, DLog's being the first
      Advised advised = (Advised) service;
      assertEquals(2, advised.getAdvisorCount());
      assertTrue(advised.getAdvisors()[0].getAdvice() instanceof DLogTraceInterceptor);
      // hence the other proxy's code ran inside the span
      assertTrue(EarlierPostProcessor.spanCurrentWhenInvoked.get());
      assertEquals(outer.getSpanId(), spanInside.get().getParentSpanId());
    }
  }

  @Test
  void spanWrapsAroundTheTransactionIncludingItsCommit() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(TracingWithTransactions.class)) {
      SpanAwareTransactionManager transactions = context.getBean(SpanAwareTransactionManager.class);
      TxOrderService service = context.getBean(TxOrderService.class);

      // one proxy, the span ahead of the transaction
      assertEquals(List.of("DLogTraceInterceptor", "TransactionInterceptor"), adviceOf(service));
      service.process(1);
      assertEquals(
          List.of("begin: span process order", "commit: span process order"), transactions.events);
    }

    List<ILoggingEvent> logged = watchLogsOf(TxOrderService.class);
    try (AnnotationConfigApplicationContext context =
            new AnnotationConfigApplicationContext(TracingWithTransactions.class);
        LogSpan outer = DLogContextHolder.rootSpan("outer")) {
      SpanAwareTransactionManager transactions = context.getBean(SpanAwareTransactionManager.class);
      transactions.failOnCommit = true;

      // the method returned, but the commit did not: still the method's span that failed
      TxOrderService service = context.getBean(TxOrderService.class);
      TransactionSystemException thrown =
          assertThrows(TransactionSystemException.class, () -> service.process(2));

      assertEquals(1, logged.size());
      assertLoggedInSpan(logged.get(0), outer, "process order", thrown);
    }
    assertNothingLeftOpen();
  }

  @Test
  void asyncMethodIsTracedWhereItRuns() throws Exception {
    for (Class<?> config : List.of(AsyncListedFirst.class, DLogListedFirst.class)) {
      try (AnnotationConfigApplicationContext context =
          new AnnotationConfigApplicationContext(config)) {
        Mailer mailer = context.getBean(Mailer.class);

        // @Async wraps the span whichever of the two is enabled first ...
        assertEquals(
            List.of("AnnotationAsyncExecutionInterceptor", "DLogTraceInterceptor"),
            adviceOf(mailer));
        assertEquals("sent", mailer.send().get(5, TimeUnit.SECONDS));

        // ... so the span is on the executor's thread, around the method itself
        assertEquals("dlog-async-worker", threadInside.get());
        assertEquals("send email", actionInside.get());
        assertNull(
            spanInside.get().getParentSpanId(), "a root span: none is current on that thread");
      } finally {
        resetCaptured();
      }
    }
    assertNothingLeftOpen();
  }

  @Test
  void postProcessorCanBeRegisteredAsABeanInsteadOfTheEnableAnnotation() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(PostProcessorAsBean.class)) {
      context.getBean(Greeter.class).greet();

      assertEquals("greet", actionInside.get());
      assertNotNull(spanInside.get(), "a span must be current inside the method");
      assertNull(spanInside.get().getParentSpanId(), "root span has no parent");
    }
    assertNothingLeftOpen();
  }

  @Test
  void postProcessorCreatedWithoutArgumentsUsesTheDefaultMode() {
    List<ILoggingEvent> logged = watchLogsOf(Repo.class, Service.class, Controller.class);
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(PostProcessorAsBeanOfTracedChain.class)) {
      assertThrows(IllegalStateException.class, () -> context.getBean(Controller.class).post());

      assertEquals(List.of("repo.save"), actionsOf(logged));
    }
    assertNothingLeftOpen();
  }

  @Test
  void interceptorGivenToAProxyOfItsOwnTracesAMethodWithoutTheAnnotationToo() {
    // no pointcut this time: the interceptor is given to the proxy directly
    ProxyFactory proxyFactory = new ProxyFactory(new PlainService());
    proxyFactory.addAdvice(new DLogTraceInterceptor());
    PlainService service = (PlainService) proxyFactory.getProxy();
    List<ILoggingEvent> logged = watchLogsOf(PlainService.class);

    assertEquals("pong", service.ping());
    // named as @DLogTrace names a method whose value is empty
    assertEquals("PlainService.ping", actionInside.get());
    assertNothingLeftOpen();

    assertThrows(IllegalStateException.class, service::fail);
    // and its exception is logged, in the default mode
    assertEquals(List.of("PlainService.fail"), actionsOf(logged));
    assertNothingLeftOpen();
  }

  @Test
  void interceptorTracesAProxyThatConsistsOfAdvicesOnly() {
    // no target behind it: the advice below the interceptor answers the call, as a stub would
    ProxyFactory proxyFactory = new ProxyFactory();
    proxyFactory.setInterfaces(Greeter.class);
    proxyFactory.addAdvice(new DLogTraceInterceptor());
    proxyFactory.addAdvice(
        (MethodInterceptor)
            invocation -> {
              captureCurrent();
              return "hi";
            });
    Greeter greeter = (Greeter) proxyFactory.getProxy();

    assertEquals("hi", greeter.greet());
    // with no target class, the annotation is read off the method the proxy was called through
    assertEquals("greet", actionInside.get());
    assertNothingLeftOpen();
  }

  @Test
  void registrarImportedWithoutTheEnableAnnotationFailsTheContext() {
    // straight, instead of through the annotation that carries the settings
    IllegalArgumentException thrown =
        assertThrows(
            IllegalArgumentException.class,
            () -> new AnnotationConfigApplicationContext(RegistrarImportedByHand.class));

    // naming the class that has to carry the annotation
    assertTrue(thrown.getMessage().contains(RegistrarImportedByHand.class.getName()));
  }

  // ---- configurations ---------------------------------------------------------------------------

  @Configuration
  @EnableDLogAopBasedMethodsLogging
  static class TracingEnabled {
    @Bean
    OrderService orderService() {
      return new OrderService();
    }

    @Bean
    Greeter greeter() {
      return new PoliteGreeter();
    }

    @Bean
    Pricer pricer() {
      return new DefaultPricer();
    }

    @Bean
    ReportService reportService() {
      return new ReportService();
    }

    @Bean
    PlainService plainService() {
      return new PlainService();
    }

    @Bean
    OnlyFinalTraced onlyFinalTraced() {
      return new OnlyFinalTraced();
    }

    @Bean
    OnlyPrivateOrStaticTraced onlyPrivateOrStaticTraced() {
      return new OnlyPrivateOrStaticTraced();
    }

    @Bean
    FileBackedReader fileBackedReader() {
      return new FileBackedReader();
    }

    @Bean
    EagerReader eagerReader() {
      return new EagerReader();
    }

    @Bean
    ThrowingGreeter throwingGreeter() {
      return new AngryGreeter();
    }

    @Bean
    ComposedService composedService() {
      return new ComposedService();
    }

    @Bean
    Repo repo() {
      return new Repo();
    }

    @Bean
    Service service(Repo repo) {
      return new Service(repo);
    }

    @Bean
    Controller controller(Service service) {
      return new Controller(service);
    }

    @Bean
    WrappingService wrappingService(Repo repo) {
      return new WrappingService(repo);
    }

    @Bean
    Quiet quiet() {
      return new Quiet();
    }

    @Bean
    Caller caller(Quiet quiet) {
      return new Caller(quiet);
    }

    @Bean
    Notifier notifier() {
      return new Notifier();
    }

    @Bean
    Stock stock() {
      return new Stock();
    }

    @Bean
    Meter meter() {
      return new Meter();
    }

    @Bean
    FlakyBlobReader flakyBlobReader() {
      return new FlakyBlobReader();
    }

    @Bean
    BestEffortService bestEffortService(Repo repo) {
      return new BestEffortService(repo);
    }
  }

  /**
   * Defines a chain of three traced methods, in which the controller calls the service and the
   * service calls the repository.
   */
  static class TracedChain {
    @Bean
    Repo repo() {
      return new Repo();
    }

    @Bean
    Service service(Repo repo) {
      return new Service(repo);
    }

    @Bean
    Controller controller(Service service) {
      return new Controller(service);
    }
  }

  @Configuration
  @EnableDLogAopBasedMethodsLogging(loggingMode = DLogExceptionLoggingMode.LOG_FIRST_OCCURRENCE)
  static class TracingFirstOccurrence extends TracedChain {}

  @Configuration
  @EnableDLogAopBasedMethodsLogging(loggingMode = DLogExceptionLoggingMode.LOG_EVERY_OCCURRENCE)
  static class TracingEveryOccurrence extends TracedChain {}

  @Configuration
  @EnableDLogAopBasedMethodsLogging(loggingMode = DLogExceptionLoggingMode.DO_NOT_LOG)
  static class TracingDoNotLog extends TracedChain {
    @Bean
    Loud loud() {
      return new Loud();
    }
  }

  @Configuration
  @EnableDLogAopBasedMethodsLogging(order = 5)
  static class TracingOrderedFirst {
    @Bean
    Greeter greeter() {
      return new PoliteGreeter();
    }
  }

  @Configuration
  @EnableDLogAopBasedMethodsLogging
  static class TracingALambda {
    // the annotation is on Greeter.greet(); the lambda itself carries nothing
    @Bean
    Greeter greeter() {
      return () -> {
        captureCurrent();
        return "hi";
      };
    }
  }

  /** Has beans that are JDK proxies of their interfaces, as clients of other services are. */
  @Configuration
  @EnableDLogAopBasedMethodsLogging
  static class TracingJdkProxies {
    @Bean
    Greeter greeter() {
      return (Greeter)
          Proxy.newProxyInstance(
              Greeter.class.getClassLoader(),
              new Class<?>[] {Greeter.class},
              (proxy, method, args) -> {
                captureCurrent();
                return "hi";
              });
    }

    @Bean
    ThrowingGreeter throwingGreeter() {
      return (ThrowingGreeter)
          Proxy.newProxyInstance(
              ThrowingGreeter.class.getClassLoader(),
              new Class<?>[] {ThrowingGreeter.class},
              (proxy, method, args) -> {
                throw new IllegalStateException("boom");
              });
    }
  }

  @Configuration
  @EnableDLogAopBasedMethodsLogging
  static class TracingUnproxyable {
    @Bean
    FinalService finalService() {
      return new FinalService();
    }

    @Bean
    FinalService finalServiceAgain() {
      return new FinalService();
    }

    @Bean
    SealedService sealedService() {
      return new SealedService();
    }
  }

  @Configuration
  @EnableDLogAopBasedMethodsLogging
  static class TracingWithNoThrowOnPrimitiveReturn {
    @Bean
    Counter counter() {
      return new Counter();
    }
  }

  /** Has a bean that is a JDK proxy; only its interface declares the traced method. */
  @Configuration
  @EnableDLogAopBasedMethodsLogging
  static class TracingWithNoThrowOnPrimitiveReturnOfJdkProxy {
    @Bean
    Sizer sizer() {
      return (Sizer)
          Proxy.newProxyInstance(
              Sizer.class.getClassLoader(),
              new Class<?>[] {Sizer.class},
              (proxy, method, args) -> 0);
    }
  }

  @Configuration
  @EnableDLogAopBasedMethodsLogging
  static class TracingRegisteredTwice {
    // Under a name of its own: with the one the annotation used to register, the two would clash
    @Bean
    static DLogTraceBeanPostProcessor dLogTraceBeanPostProcessorByHand() {
      return new DLogTraceBeanPostProcessor();
    }

    @Bean
    Greeter greeter() {
      return new PoliteGreeter();
    }
  }

  @Configuration
  @EnableDLogAopBasedMethodsLogging
  @EnableTransactionManagement
  static class TracingWithTransactions {
    @Bean
    SpanAwareTransactionManager transactionManager() {
      return new SpanAwareTransactionManager();
    }

    @Bean
    TxOrderService txOrderService() {
      return new TxOrderService();
    }
  }

  /**
   * Provides the beans for {@link AsyncListedFirst} and {@link DLogListedFirst}, which differ only
   * in the order in which {@code @EnableAsync} and {@code @EnableDLogAopBasedMethodsLogging} are
   * listed.
   */
  static class TracedAsync {
    @Bean(destroyMethod = "shutdown")
    ExecutorService taskExecutor() {
      return Executors.newSingleThreadExecutor(r -> new Thread(r, "dlog-async-worker"));
    }

    @Bean
    Mailer mailer() {
      return new Mailer();
    }
  }

  @Configuration
  @EnableAsync
  @EnableDLogAopBasedMethodsLogging
  static class AsyncListedFirst extends TracedAsync {}

  @Configuration
  @EnableDLogAopBasedMethodsLogging
  @EnableAsync
  static class DLogListedFirst extends TracedAsync {}

  @Configuration
  @EnableDLogAopBasedMethodsLogging
  static class TracingBehindAnotherProxy {
    /**
     * Creates a post-processor that is ordered before DLog's post-processor, so that it proxies the
     * bean first, as the proxy creator of {@code @Transactional} does.
     */
    @Bean
    static EarlierPostProcessor earlierPostProcessor() {
      EarlierPostProcessor ret = new EarlierPostProcessor();
      ret.setOrder(Ordered.HIGHEST_PRECEDENCE);
      return ret;
    }

    @Bean
    OrderService orderService() {
      return new OrderService();
    }
  }

  @Configuration
  static class PostProcessorAsBean {
    @Bean
    static DLogTraceBeanPostProcessor dLogTraceBeanPostProcessor() {
      return new DLogTraceBeanPostProcessor();
    }

    @Bean
    Greeter greeter() {
      return new PoliteGreeter();
    }
  }

  /** Registers the post-processor by hand, without the enable annotation, on the traced chain. */
  @Configuration
  static class PostProcessorAsBeanOfTracedChain extends TracedChain {
    @Bean
    static DLogTraceBeanPostProcessor dLogTraceBeanPostProcessor() {
      return new DLogTraceBeanPostProcessor();
    }
  }

  /**
   * Imports the registrar directly and without the enable annotation, which only a class of its own
   * package can do.
   */
  @Configuration
  @Import(DLogAopBasedMethodsLoggingRegistrar.class)
  static class RegistrarImportedByHand {}

  /**
   * Stands in for whatever proxies a bean before DLog gets to it, for example the proxy creator of
   * {@code @Transactional}.
   */
  public static class EarlierPostProcessor extends AbstractAdvisingBeanPostProcessor {
    static final AtomicBoolean spanCurrentWhenInvoked = new AtomicBoolean();

    EarlierPostProcessor() {
      this.advisor =
          new DefaultPointcutAdvisor(
              new StaticMethodMatcherPointcut() {
                @Override
                public boolean matches(Method method, Class<?> targetClass) {
                  return targetClass == OrderService.class;
                }
              },
              (MethodInterceptor)
                  invocation -> {
                    spanCurrentWhenInvoked.set(DLogContextHolder.getIfPresent() != null);
                    return invocation.proceed();
                  });
      setProxyTargetClass(true);
    }
  }

  /**
   * Stands in for a transaction manager and records whether a span is current when it begins and
   * ends a transaction. It can also be made to fail on commit, as happens when a constraint is
   * violated on flush.
   */
  public static class SpanAwareTransactionManager implements PlatformTransactionManager {
    final List<String> events = new ArrayList<>();
    volatile boolean failOnCommit;

    @Override
    public TransactionStatus getTransaction(TransactionDefinition definition) {
      events.add("begin: " + spanCurrent());
      return new SimpleTransactionStatus();
    }

    @Override
    public void commit(TransactionStatus status) {
      events.add("commit: " + spanCurrent());
      if (failOnCommit) {
        failOnCommit = false;
        throw new TransactionSystemException("constraint violated on flush");
      }
    }

    @Override
    public void rollback(TransactionStatus status) {
      events.add("rollback: " + spanCurrent());
    }

    private static String spanCurrent() {
      LogSpan span = DLogContextHolder.getIfPresent();
      return span == null ? "no span" : "span " + MDC.get(DLogContextKeys.DLOG_ACTION);
    }
  }

  // ---- the traced beans -------------------------------------------------------------------------

  public static class OrderService {
    @DLogTrace("process order")
    public String processOrder(long orderId) {
      captureCurrent();
      return "order-" + orderId;
    }

    @DLogTrace("fail")
    public String fail(RuntimeException exception) {
      captureCurrent();
      throw exception;
    }

    @DLogTrace("read")
    public String read() throws IOException {
      throw new IOException("boom");
    }

    /**
     * Calls a traced method the way code of the same class does, that is, through {@code this} and
     * not through the proxy.
     */
    public String callFromWithin(long orderId) {
      return processOrder(orderId);
    }
  }

  /**
   * Has a method that is both traced and transactional, so that the span has to wrap the
   * transaction, commit included.
   */
  public static class TxOrderService {
    @DLogTrace("process order")
    @Transactional
    public String process(long orderId) {
      return "order-" + orderId;
    }
  }

  /** Has a method that is both traced and asynchronous. */
  public static class Mailer {
    @Async
    @DLogTrace("send email")
    public Future<String> send() {
      captureCurrent();
      threadInside.set(Thread.currentThread().getName());
      return new AsyncResult<>("sent");
    }
  }

  /** Has the traced method at the bottom of the chain, and that method always fails. */
  public static class Repo {
    @DLogTrace("repo.save")
    public void save() {
      throw new IllegalStateException("db down");
    }
  }

  public static class Service {
    private final Repo repo;

    public Service(Repo repo) {
      this.repo = repo;
    }

    @DLogTrace("service.save")
    public void save() {
      repo.save();
    }
  }

  public static class Controller {
    private final Service service;

    public Controller(Service service) {
      this.service = service;
    }

    @DLogTrace("controller.post")
    public void post() {
      service.save();
    }
  }

  /** Wraps the exception of the traced method it calls into an exception of its own. */
  public static class WrappingService {
    private final Repo repo;

    public WrappingService(Repo repo) {
      this.repo = repo;
    }

    @DLogTrace("wrapping")
    public void callRepo() {
      try {
        repo.save();
      } catch (IllegalStateException exception) {
        throw new IllegalStateException("cannot save", exception);
      }
    }
  }

  /**
   * Has a traced method whose exceptions are part of the normal flow, so that they must not be
   * logged.
   */
  public static class Quiet {
    @DLogTrace(value = "quiet lookup", loggingMode = DLogExceptionLoggingMode.DO_NOT_LOG)
    public String lookup() {
      throw new IllegalArgumentException("not found");
    }
  }

  public static class Caller {
    private final Quiet quiet;

    public Caller(Quiet quiet) {
      this.quiet = quiet;
    }

    @DLogTrace("caller")
    public String call() {
      return quiet.lookup();
    }
  }

  /**
   * Has a traced method whose exceptions must be logged regardless of the mode that {@link
   * EnableDLogAopBasedMethodsLogging} gives.
   */
  public static class Loud {
    @DLogTrace(value = "charge", loggingMode = DLogExceptionLoggingMode.LOG_EVERY_OCCURRENCE)
    public void charge() {
      throw new IllegalStateException("declined");
    }
  }

  /**
   * Has a traced method that swallows its exceptions, so that its caller gets a result regardless.
   */
  public static class Notifier {
    @DLogTrace(value = "send email", exceptionHandling = DLogExceptionHandling.NO_THROW)
    public String send(long userId) {
      captureCurrent();
      throw new IllegalStateException("mail server down");
    }
  }

  /** Has a traced method whose exceptions are unexpected, so that they are reported at ERROR. */
  public static class Stock {
    @DLogTrace(value = "reserve", exceptionLogLevel = org.slf4j.event.Level.ERROR)
    public void reserve(long itemId) {
      captureCurrent();
      throw new IllegalStateException("reservation lost");
    }
  }

  /**
   * Has a traced method that returns a primitive type and rethrows its exceptions, as is the
   * default.
   */
  public static class Meter {
    @DLogTrace("measure")
    public long measure() {
      captureCurrent();
      return 5L;
    }
  }

  /** Declares a traced method that swallows the checked exception it throws. */
  public interface BlobReader {
    @DLogTrace(value = "read", exceptionHandling = DLogExceptionHandling.NO_THROW)
    String read() throws IOException;
  }

  public static class FlakyBlobReader implements BlobReader {
    @Override
    public String read() throws IOException {
      throw new IOException("boom");
    }
  }

  /** Has a traced method that swallows the exception of the traced method it calls. */
  public static class BestEffortService {
    private final Repo repo;

    public BestEffortService(Repo repo) {
      this.repo = repo;
    }

    @DLogTrace(value = "best effort", exceptionHandling = DLogExceptionHandling.NO_THROW)
    public String callRepo() {
      repo.save();
      return "done";
    }
  }

  /** Has a traced method that swallows its exceptions although it returns a primitive type. */
  public static class Counter {
    @DLogTrace(value = "count", exceptionHandling = DLogExceptionHandling.NO_THROW)
    public int count() {
      return 1;
    }
  }

  /**
   * Declares a traced method that swallows its exceptions and returns a primitive type, for a bean
   * that is a JDK proxy and declares nothing itself.
   */
  public interface Sizer {
    @DLogTrace(value = "size", exceptionHandling = DLogExceptionHandling.NO_THROW)
    int size();
  }

  public interface Greeter {
    @DLogTrace("greet")
    String greet();
  }

  /** Implements the interface method without repeating its {@link DLogTrace} annotation. */
  public static class PoliteGreeter implements Greeter {
    @Override
    public String greet() {
      captureCurrent();
      return "hi";
    }
  }

  public interface Pricer {
    @DLogTrace("from the interface")
    String price();
  }

  public static class DefaultPricer implements Pricer {
    @Override
    @DLogTrace("from the implementation")
    public String price() {
      captureCurrent();
      return "1";
    }
  }

  public static class ReportService {
    @DLogTrace
    public void generate() {
      captureCurrent();
    }
  }

  public static class PlainService {
    public String ping() {
      captureCurrent();
      return "pong";
    }

    public String fail() {
      throw new IllegalStateException("boom");
    }
  }

  public static class OnlyFinalTraced {
    @DLogTrace("fixed")
    public final String fixed() {
      captureCurrent();
      return "fixed";
    }
  }

  /**
   * Has one traced private method, which a public method of the class calls, and one traced static
   * method.
   */
  public static class OnlyPrivateOrStaticTraced {
    @DLogTrace("hidden")
    private String hidden() {
      captureCurrent();
      return "hidden";
    }

    @DLogTrace("static")
    public static String staticTraced() {
      captureCurrent();
      return "static";
    }

    public String callHidden() {
      return hidden();
    }
  }

  public abstract static class BaseReader {
    @DLogTrace("load")
    public String load() {
      throw new IllegalStateException("boom");
    }
  }

  /**
   * Inherits the traced method without overriding it, so that the method belongs to the base class.
   */
  public static class FileBackedReader extends BaseReader {}

  /** Overrides the traced method without repeating the annotation. */
  public static class EagerReader extends BaseReader {
    @Override
    public String load() {
      captureCurrent();
      throw new IllegalStateException("boom");
    }
  }

  /**
   * Is final, and a proxy is a subclass of the class it wraps, so that no proxy can be created for
   * this class.
   */
  public static final class FinalService {
    @DLogTrace("fixed class")
    public String go() {
      captureCurrent();
      return "x";
    }
  }

  /**
   * Is sealed, and a subclass of a sealed class has to be one of the classes it permits, which a
   * proxy is not, so that no proxy can be created for this class.
   */
  public static sealed class SealedService permits OpenService {
    @DLogTrace("sealed class")
    public String go() {
      captureCurrent();
      return "x";
    }
  }

  /** Is not a bean; it exists only because a sealed class has to name its subclasses. */
  public static non-sealed class OpenService extends SealedService {}

  /**
   * Carries the annotation on its method, and the implementation of that method is where the
   * exception is thrown.
   */
  public interface ThrowingGreeter {
    @DLogTrace("greet")
    String greet();
  }

  public static class AngryGreeter implements ThrowingGreeter {
    @Override
    public String greet() {
      throw new IllegalStateException("boom");
    }
  }

  @Target(ElementType.METHOD)
  @Retention(RetentionPolicy.RUNTIME)
  @DLogTrace("composed")
  @interface ComposedTrace {}

  public static class ComposedService {
    @ComposedTrace
    public String run() {
      captureCurrent();
      return "done";
    }
  }

  // ---- helpers ----------------------------------------------------------------------------------

  private record Watch(Logger logger, ListAppender<ILoggingEvent> appender) {}

  static void captureCurrent() {
    spanInside.set(DLogContextHolder.get());
    actionInside.set(MDC.get(DLogContextKeys.DLOG_ACTION));
  }

  private static void assertSameSpan(LogSpan expected, LogSpan actual) {
    assertNotNull(actual, "a span must be current inside the method");
    assertEquals(expected.getTraceId(), actual.getTraceId());
    assertEquals(expected.getSpanId(), actual.getSpanId());
    assertEquals(expected.getParentSpanId(), actual.getParentSpanId());
  }

  private static void assertLoggedInSpan(
      ILoggingEvent event, LogSpan parent, String action, Throwable exception) {
    assertEquals(parent.getTraceId(), event.getMDCPropertyMap().get(DLogContextKeys.DLOG_TRACE_ID));
    assertEquals(action, event.getMDCPropertyMap().get(DLogContextKeys.DLOG_ACTION));
    assertEquals(
        parent.getSpanId(), event.getMDCPropertyMap().get(DLogContextKeys.DLOG_PARENT_SPAN_ID));
    // not in the parent span, but in the method's own child span
    assertNotEquals(
        parent.getSpanId(), event.getMDCPropertyMap().get(DLogContextKeys.DLOG_SPAN_ID));
    assertEquals(exception.getClass().getName(), event.getThrowableProxy().getClassName());
    assertEquals(exception.getMessage(), event.getThrowableProxy().getMessage());
  }

  private static void assertNothingLeftOpen() {
    assertNull(DLogContextHolder.getIfPresent());
    assertNull(MDC.get(DLogContextKeys.DLOG_TRACE_ID));
    assertNull(MDC.get(DLogContextKeys.DLOG_SPAN_ID));
    assertNull(MDC.get(DLogContextKeys.DLOG_ACTION));
  }

  /** Returns the simple class names of the advice that the proxy is made of, outermost first. */
  private static List<String> adviceOf(Object bean) {
    return Arrays.stream(((Advised) bean).getAdvisors())
        .map(Advisor::getAdvice)
        .map(advice -> advice.getClass().getSimpleName())
        .collect(Collectors.toList());
  }

  private static List<String> actionsOf(List<ILoggingEvent> events) {
    return events.stream()
        .map(event -> event.getMDCPropertyMap().get(DLogContextKeys.DLOG_ACTION))
        .collect(Collectors.toList());
  }

  private static List<String> spanIdsOf(List<ILoggingEvent> events) {
    return events.stream()
        .map(event -> event.getMDCPropertyMap().get(DLogContextKeys.DLOG_SPAN_ID))
        .collect(Collectors.toList());
  }

  private static List<Level> levelsOf(List<ILoggingEvent> events) {
    return events.stream().map(ILoggingEvent::getLevel).collect(Collectors.toList());
  }

  private static LoggerContext loggerContext() {
    return (LoggerContext) LoggerFactory.getILoggerFactory();
  }

  /**
   * Makes the loggers of the given classes collect what they log, for example the exceptions thrown
   * by the methods declared there, in one list. Logback fills an event's MDC lazily, on first read,
   * so each event is prepared when it is appended, while its span is still open. The test is
   * skipped when Logback is not the SLF4J provider.
   *
   * @param loggedUnder the classes whose loggers collect their records
   * @return the list that the records are added to, in the order in which they are logged
   */
  private List<ILoggingEvent> watchLogsOf(Class<?>... loggedUnder) {
    Assumptions.assumeTrue(
        LoggerFactory.getILoggerFactory() instanceof LoggerContext,
        "Logback is not the SLF4J provider on this classpath");
    List<ILoggingEvent> ret = new ArrayList<>();
    for (Class<?> clazz : loggedUnder) {
      Logger logger = loggerContext().getLogger(clazz);
      ListAppender<ILoggingEvent> appender =
          new ListAppender<>() {
            @Override
            protected void append(ILoggingEvent event) {
              event.prepareForDeferredProcessing();
              super.append(event);
            }
          };
      appender.list = ret;
      appender.start();
      logger.addAppender(appender);
      watches.add(new Watch(logger, appender));
    }
    return ret;
  }
}
