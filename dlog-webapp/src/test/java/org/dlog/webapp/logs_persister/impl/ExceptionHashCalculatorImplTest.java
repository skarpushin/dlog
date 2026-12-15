package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.StackTraceRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Unit tests for exception hash stability: stack traces which differ only in run-specific fragments
 * of generated class names must produce the same hash, otherwise two logically identical exceptions
 * would be registered as two distinct exceptions just because the JVM assigned different counters
 * this time.
 *
 * <p>The issue scenario: one trace passes through {@code
 * jdk.internal.reflect.GeneratedMethodAccessor96} while another (from a different JVM run) passes
 * through {@code GeneratedMethodAccessor93} - all other frames are equal, so the hashes must be
 * equal too.
 *
 * <p>Runs without any database: exercises {@link ExceptionHashCalculatorImpl#buildHashSrc} and
 * {@link ExceptionHashCalculatorImpl#stripDynamicNameFragments} directly.
 */
class ExceptionHashCalculatorImplTest {

  /** The exact scenario from the issue: only the generated accessor counter differs. */
  @Test
  void generatedAccessorCounter_mustNotAffectHash() {
    ExceptionDescription trace1 =
        issueScenarioChain(
            "jdk.internal.reflect.GeneratedMethodAccessor96",
            "jdk.proxy3.$Proxy305",
            "jdk.proxy3.$Proxy306");
    ExceptionDescription trace2 =
        issueScenarioChain(
            "jdk.internal.reflect.GeneratedMethodAccessor93",
            "jdk.proxy3.$Proxy305",
            "jdk.proxy3.$Proxy306");

    assertEquals(hashOf(trace1), hashOf(trace2));
    assertEquals(srcOf(trace1), srcOf(trace2));
  }

  /** Native reflection inflation and generated accessors must have identical hash input. */
  @Test
  void reflectionInflationVariants_mustHashTheSame() {
    ExceptionDescription nativeAccessorTrace =
        exceptionWithFrames(
            frame(
                "com.aion.emr.portal.authentication.AuthenticationService",
                "authenticate",
                "AuthenticationService.java:162"),
            frame("jdk.internal.reflect.NativeMethodAccessorImpl", "invoke0", null),
            frame("jdk.internal.reflect.NativeMethodAccessorImpl", "invoke", null),
            frame("jdk.internal.reflect.DelegatingMethodAccessorImpl", "invoke", null),
            frame("java.lang.reflect.Method", "invoke", "Method.java:568"),
            frame(
                "com.aion.emr.portal.authentication.AuthenticationController",
                "getToken",
                "AuthenticationController.java:354"));
    ExceptionDescription generatedAccessorTrace =
        exceptionWithFrames(
            frame(
                "com.aion.emr.portal.authentication.AuthenticationService",
                "authenticate",
                "AuthenticationService.java:162"),
            frame("jdk.internal.reflect.GeneratedMethodAccessor912", "invoke", null),
            frame("jdk.internal.reflect.DelegatingMethodAccessorImpl", "invoke", null),
            frame("java.lang.reflect.Method", "invoke", "Method.java:568"),
            frame(
                "com.aion.emr.portal.authentication.AuthenticationController",
                "getToken",
                "AuthenticationController.java:354"));

    assertEquals(hashOf(nativeAccessorTrace), hashOf(generatedAccessorTrace));
    assertEquals(srcOf(nativeAccessorTrace), srcOf(generatedAccessorTrace));
    assertTrue(
        srcOf(nativeAccessorTrace).contains("java.lang.reflect.Method.invoke(Method.java:568)"));
  }

  /** Accessor classes from JDK 8, 17, and 18+ are plumbing regardless of their method names. */
  @ParameterizedTest
  @MethodSource("reflectionPlumbingFrames")
  void reflectionPlumbingFrames_mustBeExcludedFromHashSource(String className, String methodName) {
    ExceptionDescription expected =
        exceptionWithFrames(
            frame("com.example.Service", "run", "Service.java:10"),
            frame("java.lang.reflect.Method", "invoke", "Method.java:568"));
    ExceptionDescription withReflectionFrame =
        exceptionWithFrames(
            frame("com.example.Service", "run", "Service.java:10"),
            frame(className, methodName, null),
            frame("java.lang.reflect.Method", "invoke", "Method.java:568"));

    assertEquals(srcOf(expected), srcOf(withReflectionFrame));
  }

  static Stream<Arguments> reflectionPlumbingFrames() {
    return Stream.of(
        Arguments.of("jdk.internal.reflect.NativeMethodAccessorImpl", "invoke0"),
        Arguments.of("jdk.internal.reflect.NativeMethodAccessorImpl", "invoke"),
        Arguments.of("jdk.internal.reflect.NativeConstructorAccessorImpl", "newInstance0"),
        Arguments.of("jdk.internal.reflect.NativeConstructorAccessorImpl", "newInstance"),
        Arguments.of("jdk.internal.reflect.DelegatingMethodAccessorImpl", "invoke"),
        Arguments.of("jdk.internal.reflect.DelegatingConstructorAccessorImpl", "newInstance"),
        Arguments.of("jdk.internal.reflect.GeneratedMethodAccessor96", "invoke"),
        Arguments.of("sun.reflect.GeneratedConstructorAccessor13", "newInstance"),
        Arguments.of("sun.reflect.NativeMethodAccessorImpl", "invoke"),
        Arguments.of("sun.reflect.NativeConstructorAccessorImpl", "newInstance"),
        Arguments.of("sun.reflect.DelegatingMethodAccessorImpl", "invoke"),
        Arguments.of("sun.reflect.DelegatingConstructorAccessorImpl", "newInstance"),
        Arguments.of("jdk.internal.reflect.DirectMethodHandleAccessor", "invoke"),
        Arguments.of("jdk.internal.reflect.DirectMethodHandleAccessor$NativeAccessor", "invoke"),
        Arguments.of("jdk.internal.reflect.DirectConstructorHandleAccessor", "newInstance"),
        Arguments.of(
            "jdk.internal.reflect.DirectConstructorHandleAccessor$NativeAccessor", "newInstance"));
  }

  private static ExceptionDescription exceptionWithFrames(StackTraceRow... frames) {
    ExceptionDescription ret = new ExceptionDescription();
    ret.setExceptionClass("com.example.TestException");
    ret.setStackTrace(frames);
    return ret;
  }

  @Test
  void similarlyNamedApplicationFrame_mustNotBeExcluded() {
    ExceptionDescription expected =
        exceptionWithFrames(frame("com.example.Service", "run", "Service.java:10"));
    ExceptionDescription applicationFrame =
        exceptionWithFrames(
            frame("com.example.Service", "run", "Service.java:10"),
            frame("com.example.NativeMethodAccessorImpl", "invoke", null));

    assertNotEquals(srcOf(expected), srcOf(applicationFrame));
  }

  @Test
  void nullClassNameFrame_mustBeHandledWithoutFiltering() {
    ExceptionDescription trace =
        exceptionWithFrames(
            frame(null, "invoke", null),
            frame("java.lang.reflect.Method", "invoke", "Method.java:568"));

    assertTrue(srcOf(trace).contains("null.invoke(Unknown source)"));
  }

  /** Proxy class counters and dynamic module numbers must not affect the hash either. */
  @Test
  void proxyCountersAndModuleNumbers_mustNotAffectHash() {
    ExceptionDescription trace1 =
        issueScenarioChain(
            "jdk.internal.reflect.GeneratedMethodAccessor96",
            "jdk.proxy3.$Proxy305",
            "jdk.proxy4.$Proxy317");
    ExceptionDescription trace2 =
        issueScenarioChain(
            "jdk.internal.reflect.GeneratedMethodAccessor96",
            "jdk.proxy4.$Proxy311",
            "jdk.proxy3.$Proxy306");

    assertEquals(hashOf(trace1), hashOf(trace2));

    // JDK 8 style proxies live in com.sun.proxy without a module number - same treatment
    ExceptionDescription jdk8Trace =
        issueScenarioChain(
            "jdk.internal.reflect.GeneratedMethodAccessor96",
            "com.sun.proxy.$Proxy30",
            "com.sun.proxy.$Proxy47");
    assertNotEquals(srcOf(trace1), srcOf(jdk8Trace));
    assertEquals(srcOf(trace1), srcOf(trace2));
  }

  /** Sanity guard: normalization must not collapse genuinely different traces. */
  @Test
  void genuinelyDifferentTraces_mustStillHashDifferently() {
    ExceptionDescription trace =
        issueScenarioChain(
            "jdk.internal.reflect.GeneratedMethodAccessor96",
            "jdk.proxy3.$Proxy305",
            "jdk.proxy3.$Proxy306");
    ExceptionDescription modified =
        issueScenarioChain(
            "jdk.internal.reflect.GeneratedMethodAccessor96",
            "jdk.proxy3.$Proxy305",
            "jdk.proxy3.$Proxy306");
    modified.getStackTrace()[0].setLineNumber(447);

    assertNotEquals(hashOf(trace), hashOf(modified));
  }

  /** Table of dynamic fragments (per generator) and their normalized, stable forms. */
  static Stream<Arguments> dynamicNameCases() {
    return Stream.of(
        // JDK reflection accessor stubs
        Arguments.of(
            "jdk.internal.reflect.GeneratedMethodAccessor96.invoke(Unknown source)",
            "jdk.internal.reflect.GeneratedMethodAccessor.invoke(Unknown source)"),
        Arguments.of(
            "jdk.internal.reflect.GeneratedSerializationConstructorAccessor2.<init>(Unknown source)",
            "jdk.internal.reflect.GeneratedSerializationConstructorAccessor.<init>(Unknown source)"),
        Arguments.of(
            "sun.reflect.GeneratedConstructorAccessor13.newInstance(Unknown source)",
            "sun.reflect.GeneratedConstructorAccessor.newInstance(Unknown source)"),
        // JDK dynamic proxies (JDK 9+ module counter and class counter; JDK 8 package)
        Arguments.of(
            "jdk.proxy3.$Proxy305.getById(Unknown source)",
            "jdk.proxy.$Proxy.getById(Unknown source)"),
        Arguments.of(
            "com.sun.proxy.$Proxy30.invoke(Unknown source)",
            "com.sun.proxy.$Proxy.invoke(Unknown source)"),
        // Lambdas: JDK 9-17 ($N/0x...), JDK 18+ (/0x...), JDK 8 ($N/identityHash)
        Arguments.of(
            "com.foo.OrderService$$Lambda$12/0x00007f8b12345678.run(Native Method)",
            "com.foo.OrderService$$Lambda.run(Native Method)"),
        Arguments.of(
            "com.foo.OrderService$$Lambda/0x00007f8b12345678.run(Native Method)",
            "com.foo.OrderService$$Lambda.run(Native Method)"),
        Arguments.of(
            "com.foo.OrderService$$Lambda$12/781239466.run(Native Method)",
            "com.foo.OrderService$$Lambda.run(Native Method)"),
        // Hidden class memory addresses
        Arguments.of(
            "java.lang.invoke.LambdaForm$MH/0x00007f0d480a9c18.invoke(Native Method)",
            "java.lang.invoke.LambdaForm$MH.invoke(Native Method)"),
        // CGLIB: plain, Spring-flavored, legacy Mockito-with-CGLIB
        Arguments.of(
            "com.foo.OrderService$$EnhancerBySpringCGLIB$$8b4c2e1a.save(OrderService.java:10)",
            "com.foo.OrderService.save(OrderService.java:10)"),
        Arguments.of(
            "com.foo.OrderService$$EnhancerByCGLIB$$8b4c2e1a.save(OrderService.java:10)",
            "com.foo.OrderService.save(OrderService.java:10)"),
        Arguments.of(
            "com.foo.OrderService$$FastClassBySpringCGLIB$$8b4c2e1a.invoke(<generated>)",
            "com.foo.OrderService.invoke(<generated>)"),
        Arguments.of(
            "com.foo.OrderService$$FastClassByMockitoWithCGLIB$$8b4c2e1a.invoke(<generated>)",
            "com.foo.OrderService.invoke(<generated>)"),
        // Mockito subclass mocks
        Arguments.of(
            "com.foo.OrderService$MockitoMock$12345.toString(OrderService.java:1)",
            "com.foo.OrderService$MockitoMock$.toString(OrderService.java:1)"),
        // Javassist proxies: old and new naming schemes
        Arguments.of(
            "com.foo.OrderService_$$_javassist_12.run(Unknown source)",
            "com.foo.OrderService.run(Unknown source)"),
        Arguments.of(
            "com.foo.OrderService_$$_jvst8c0_3.run(Unknown source)",
            "com.foo.OrderService.run(Unknown source)"),
        // ByteBuddy auxiliary types
        Arguments.of(
            "com.foo.OrderService$auxiliary$1a2b3c.run(Unknown source)",
            "com.foo.OrderService$auxiliary$.run(Unknown source)"));
  }

  @ParameterizedTest
  @MethodSource("dynamicNameCases")
  void dynamicNameFragments_mustBeStripped(String input, String expected) {
    assertEquals(expected, ExceptionHashCalculatorImpl.stripDynamicNameFragments(input));
  }

  /** Plain, non-generated names must pass through unchanged. */
  @Test
  void plainNames_mustStayUntouched() {
    String[] untouched = {
      "dlogit.Boom.explode(Boom.java:42)",
      "com.aion.cportal.patient_categories.PatientCategoryServiceV2Impl"
          + ".getCategoriesByPatientId(PatientCategoryServiceV2Impl.java:112)",
      "org.summerb.easycrud.scaffold.impl.EasyCrudServiceScaffoldedImpl"
          + "$CallableMethodEasyCrudServiceImpl.call(EasyCrudServiceScaffoldedImpl.java:120)",
      "java.lang.reflect.Method.invoke(Method.java:568)",
      "com.foo.MyProxy306.invoke(Unknown source)",
      "com.foo.$ProxySnapshot.render(Unknown source)",
      "com.foo.ProxyFactory.create(Unknown source)",
      "jdk.internal.reflect.GeneratedMethodAccessor.invoke(Unknown source)"
    };
    for (String name : untouched) {
      assertEquals(name, ExceptionHashCalculatorImpl.stripDynamicNameFragments(name), name);
    }
  }

  /** Pins the algorithm: production hash is lowercase SHA-256 hex over the built hash source. */
  @Test
  void calculateExceptionHash_mustBeLowercaseSha256HexOverHashSrc() throws Exception {
    ExceptionDescription ex =
        issueScenarioChain(
            "jdk.internal.reflect.GeneratedMethodAccessor96",
            "jdk.proxy3.$Proxy305",
            "jdk.proxy3.$Proxy306");

    MessageDigest md = MessageDigest.getInstance("SHA-256");
    byte[] digest = md.digest(srcOf(ex).getBytes(StandardCharsets.UTF_8));
    StringBuilder expected = new StringBuilder(digest.length * 2);
    for (byte b : digest) {
      expected.append(String.format("%02x", b));
    }

    assertEquals(expected.toString(), hashOf(ex));
  }

  /** Null-safety of the hash source builder, mirroring production semantics. */
  @Test
  void buildHashSrc_handlesNulls() {
    assertEquals("", ExceptionHashCalculatorImpl.buildHashSrc(null));
    assertEquals("", ExceptionHashCalculatorImpl.buildHashSrc(new ExceptionDescription[0]));
    assertEquals("", ExceptionHashCalculatorImpl.buildHashSrc(new ExceptionDescription[] {null}));

    ExceptionDescription nullClass = new ExceptionDescription();
    assertEquals(
        "<null>", ExceptionHashCalculatorImpl.buildHashSrc(new ExceptionDescription[] {nullClass}));
  }

  /**
   * Builds the exception chain from the issue: {@code EntityNotFoundException} raised through
   * scaffolded EasyCrud service calls, wrapped by Spring AOP proxies and JDK reflection accessors.
   */
  private static ExceptionDescription issueScenarioChain(
      String accessorClass, String innerProxyClass, String outerProxyClass) {
    List<StackTraceRow> frames = new ArrayList<>();
    frames.add(
        frame(
            "org.summerb.easycrud.impl.EasyCrudServiceImpl",
            "getById",
            "EasyCrudServiceImpl.java:446"));
    frames.add(frame(accessorClass, "invoke", null));
    frames.add(
        frame(
            "jdk.internal.reflect.DelegatingMethodAccessorImpl",
            "invoke",
            "DelegatingMethodAccessorImpl.java:43"));
    frames.add(frame("java.lang.reflect.Method", "invoke", "Method.java:568"));
    frames.add(
        frame(
            "org.summerb.easycrud.scaffold.impl.EasyCrudServiceScaffoldedImpl"
                + "$CallableMethodEasyCrudServiceImpl",
            "call",
            "EasyCrudServiceScaffoldedImpl.java:120"));
    frames.add(
        frame(
            "org.summerb.easycrud.scaffold.impl.EasyCrudServiceScaffoldedImpl",
            "invoke",
            "EasyCrudServiceScaffoldedImpl.java:67"));
    frames.add(frame(innerProxyClass, "getById", null));
    frames.add(frame(accessorClass, "invoke", null));
    frames.add(
        frame(
            "jdk.internal.reflect.DelegatingMethodAccessorImpl",
            "invoke",
            "DelegatingMethodAccessorImpl.java:43"));
    frames.add(frame("java.lang.reflect.Method", "invoke", "Method.java:568"));
    frames.add(
        frame(
            "org.springframework.aop.support.AopUtils",
            "invokeJoinpointUsingReflection",
            "AopUtils.java:360"));
    frames.add(
        frame(
            "org.springframework.aop.framework.JdkDynamicAopProxy",
            "invoke",
            "JdkDynamicAopProxy.java:216"));
    frames.add(frame(outerProxyClass, "getById", null));
    frames.add(
        frame(
            "com.aion.cportal.patient_categories.PatientCategoryServiceV2Impl",
            "getCategoriesByPatientId",
            "PatientCategoryServiceV2Impl.java:112"));

    ExceptionDescription ret = new ExceptionDescription();
    ret.setExceptionClass("org.summerb.easycrud.exceptions.EntityNotFoundException");
    ret.setMessage("Entity not found, code = term.patient, id = 0");
    ret.setStackTrace(frames.toArray(new StackTraceRow[0]));
    return ret;
  }

  /**
   * @param location {@code "File.java:NN"} or {@code null} for "(Unknown source)" frames
   */
  private static StackTraceRow frame(String className, String methodName, String location) {
    StackTraceRow ret = new StackTraceRow();
    ret.setClassName(className);
    ret.setMethodName(methodName);
    if (location == null) {
      return ret;
    }
    int colon = location.lastIndexOf(':');
    ret.setFileName(location.substring(0, colon));
    ret.setLineNumber(Integer.parseInt(location.substring(colon + 1)));
    return ret;
  }

  private static String srcOf(ExceptionDescription ex) {
    return ExceptionHashCalculatorImpl.buildHashSrc(new ExceptionDescription[] {ex});
  }

  /** Production hash path: {@link ExceptionHashCalculatorImpl#calculateExceptionHash}. */
  private static String hashOf(ExceptionDescription ex) {
    return new ExceptionHashCalculatorImpl()
        .calculateExceptionHash(new ExceptionDescription[] {ex});
  }
}
