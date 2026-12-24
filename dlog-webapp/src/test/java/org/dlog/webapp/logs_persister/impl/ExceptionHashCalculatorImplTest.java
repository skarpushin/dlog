package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Verifies the stability of the exception hash: stack traces which differ only in run-specific
 * fragments of generated class names must produce the same hash, otherwise two logically identical
 * exceptions would be registered as two distinct exceptions just because the JVM assigned different
 * counters this time. The same holds, in the fallback, for frames whose source location changed
 * because their class was recompiled: a frame is identified by its class and method, not by the
 * line it sits on. In own code mode only the frames of the configured own code packages are hashed,
 * each with its line number, so another line anywhere in the own code is another exception.
 *
 * <p>In the issue scenario, one trace passes through {@code
 * jdk.internal.reflect.GeneratedMethodAccessor96} while another one (from a different JVM run)
 * passes through {@code GeneratedMethodAccessor93}; all other frames are equal, so the hashes must
 * be equal too.
 *
 * <p>Runs without any database: exercises {@link ExceptionHashCalculatorImpl#buildHashSrc} and
 * {@link ExceptionHashCalculatorImpl#stripDynamicNameFragments} directly.
 */
class ExceptionHashCalculatorImplTest {

  /**
   * Real stack traces of the same exception recorded in two app runs, see the tests using them. The
   * application's package and its class names are anonymized in the fixtures.
   */
  private static final String REAL_TRACE_1 = "exception-hash/validation-exception-trace-1.txt";

  private static final String REAL_TRACE_2 = "exception-hash/validation-exception-trace-2.txt";

  /**
   * Holds the SHA-256 of the normalized call chain of {@link #REAL_TRACE_1}, which pins the hash
   * definition.
   */
  private static final String HASH_OF_REAL_TRACE =
      "417ea38385ccbecab132fd89ef0405fd02691cac12fa08ce0222c195a1d58024";

  /** Holds the own base package of the application in which the real traces were recorded. */
  private static final String APPLICATION_BASE_PACKAGE = "com.acme.";

  /**
   * Holds the SHA-256 of the own code mode hash source of {@link #REAL_TRACE_1} with {@link
   * #APPLICATION_BASE_PACKAGE} configured, which pins the own code mode hash definition.
   */
  private static final String HASH_OF_REAL_TRACE_IN_OWN_CODE_MODE =
      "e0d596fbc518aed420e73c1677f0efcb77bdaa9a30a32896e17d30067483e289";

  /**
   * Reproduces the exact scenario from the issue, in which only the generated accessor counter
   * differs.
   */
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
                "com.acme.emr.portal.authentication.AuthenticationService",
                "authenticate",
                "AuthenticationService.java:162"),
            frame("jdk.internal.reflect.NativeMethodAccessorImpl", "invoke0", null),
            frame("jdk.internal.reflect.NativeMethodAccessorImpl", "invoke", null),
            frame("jdk.internal.reflect.DelegatingMethodAccessorImpl", "invoke", null),
            frame("java.lang.reflect.Method", "invoke", "Method.java:568"),
            frame(
                "com.acme.emr.portal.authentication.AuthenticationController",
                "getToken",
                "AuthenticationController.java:354"));
    ExceptionDescription generatedAccessorTrace =
        exceptionWithFrames(
            frame(
                "com.acme.emr.portal.authentication.AuthenticationService",
                "authenticate",
                "AuthenticationService.java:162"),
            frame("jdk.internal.reflect.GeneratedMethodAccessor912", "invoke", null),
            frame("jdk.internal.reflect.DelegatingMethodAccessorImpl", "invoke", null),
            frame("java.lang.reflect.Method", "invoke", "Method.java:568"),
            frame(
                "com.acme.emr.portal.authentication.AuthenticationController",
                "getToken",
                "AuthenticationController.java:354"));

    assertEquals(hashOf(nativeAccessorTrace), hashOf(generatedAccessorTrace));
    assertEquals(srcOf(nativeAccessorTrace), srcOf(generatedAccessorTrace));
    assertTrue(srcOf(nativeAccessorTrace).contains("java.lang.reflect.Method.invoke"));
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

    assertTrue(srcOf(trace).contains("null.invoke"));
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

  /**
   * Line numbers change whenever a frame's class is recompiled and may be absent altogether when
   * the class was loaded without debug info; neither must affect the hash, in any frame.
   */
  @Test
  void lineNumbersAndSourceFiles_mustNotAffectHash() {
    ExceptionDescription trace =
        exceptionWithFrames(
            frame("com.example.Service", "run", "Service.java:10"),
            frame("com.example.Controller", "call", "Controller.java:20"));
    ExceptionDescription recompiled =
        exceptionWithFrames(
            frame("com.example.Service", "run", "Service.java:997"),
            frame("com.example.Controller", "call", "Controller.java:998"));
    ExceptionDescription noDebugInfo =
        exceptionWithFrames(
            frame("com.example.Service", "run", null),
            frame("com.example.Controller", "call", null));

    assertEquals(srcOf(trace), srcOf(recompiled));
    assertEquals(srcOf(trace), srcOf(noDebugInfo));
    assertEquals(hashOf(trace), hashOf(recompiled));
    assertEquals(hashOf(trace), hashOf(noDebugInfo));
  }

  /** Guards that normalization does not collapse genuinely different traces. */
  @Test
  void genuinelyDifferentTraces_mustStillHashDifferently() {
    ExceptionDescription trace =
        issueScenarioChain(
            "jdk.internal.reflect.GeneratedMethodAccessor96",
            "jdk.proxy3.$Proxy305",
            "jdk.proxy3.$Proxy306");

    ExceptionDescription otherMethod =
        issueScenarioChain(
            "jdk.internal.reflect.GeneratedMethodAccessor96",
            "jdk.proxy3.$Proxy305",
            "jdk.proxy3.$Proxy306");
    otherMethod.getStackTrace()[0].setMethodName("differentMethod");
    assertNotEquals(hashOf(trace), hashOf(otherMethod));

    ExceptionDescription otherExceptionClass =
        issueScenarioChain(
            "jdk.internal.reflect.GeneratedMethodAccessor96",
            "jdk.proxy3.$Proxy305",
            "jdk.proxy3.$Proxy306");
    otherExceptionClass.setExceptionClass("java.lang.IllegalStateException");
    assertNotEquals(hashOf(trace), hashOf(otherExceptionClass));
  }

  /**
   * Elements of the hash source must not blend into each other: {@code dlogit.A.m} followed by
   * {@code cd.E.n} reads the same as {@code dlogit.A.mc} followed by {@code d.E.n} unless every
   * element is terminated.
   */
  @Test
  void adjacentFrames_mustNotBlendIntoEachOther() {
    ExceptionDescription trace =
        exceptionWithFrames(frame("dlogit.A", "m", "A.java:1"), frame("cd.E", "n", "E.java:2"));
    ExceptionDescription blended =
        exceptionWithFrames(frame("dlogit.A", "mc", "A.java:1"), frame("d.E", "n", "E.java:2"));

    assertNotEquals(srcOf(trace), srcOf(blended));
  }

  /**
   * Reproduces the real-world case from 2026-12-17, in which the same {@code ValidationException}
   * was recorded in two app runs (02:00 and 09:15). The raw traces differ in three ways, none of
   * which changes the nature of the exception:
   *
   * <ul>
   *   <li>generated accessor counters: {@code GeneratedMethodAccessor129} in one trace, {@code
   *       GeneratedMethodAccessor986} and {@code GeneratedMethodAccessor762} in the other;
   *   <li>reflection strategy: {@code NativeMethodAccessorImpl} frames in one trace instead of
   *       {@code GeneratedMethodAccessor} frames in the other;
   *   <li>line number of an application frame: {@code EasyCrudServiceScaffoldedImpl.invoke} at line
   *       78 in one trace and line 67 in the other.
   * </ul>
   *
   * <p>Both traces must convert to the same hash source and hence to the same hash.
   */
  @Test
  void sameExceptionInDifferentAppRuns_mustHashTheSame() {
    ExceptionDescription trace1 = traceFromResource(REAL_TRACE_1);
    ExceptionDescription trace2 = traceFromResource(REAL_TRACE_2);

    // Precondition: the raw traces are not identical
    assertNotEquals(rawFrames(trace1), rawFrames(trace2));

    assertEquals(srcOf(trace1), srcOf(trace2));
    assertEquals(hashOf(trace1), hashOf(trace2));
  }

  /**
   * Pins how the real trace is converted into the hash source: the exception class followed by one
   * {@code class.method} line per frame - reflection plumbing frames dropped, dynamic name
   * fragments stripped, source locations removed. 208 raw frames become 195 lines.
   */
  @Test
  void realTrace_mustConvertToNormalizedCallChain() {
    String src = srcOf(traceFromResource(REAL_TRACE_1));
    List<String> lines = src.lines().collect(Collectors.toUnmodifiableList());

    // The top of the trace, as converted, including the frames the two real traces differ in
    assertEquals(
        List.of(
            "org.summerb.validation.ValidationException",
            "com.acme.emr.common.easy_crud.easy_crud_beans.ValidationContextEx.throwIfHasErrors",
            "org.summerb.easycrud.validation.EasyCrudValidationStrategyAbstract.validateForUpdate",
            "org.summerb.easycrud.wireTaps.EasyCrudWireTapValidationImpl.beforeUpdate",
            "org.summerb.easycrud.wireTaps.EasyCrudWireTapDelegatingImpl.beforeUpdate",
            "org.summerb.easycrud.impl.EasyCrudServiceImpl.update",
            "java.lang.reflect.Method.invoke",
            "org.summerb.easycrud.scaffold.impl."
                + "EasyCrudServiceScaffoldedImpl$CallableMethodEasyCrudServiceImpl.call",
            "org.summerb.easycrud.scaffold.impl.EasyCrudServiceScaffoldedImpl.invoke",
            "jdk.proxy.$Proxy.update",
            "java.lang.reflect.Method.invoke"),
        lines.subList(0, 11));

    assertEquals(196, lines.size(), "1 exception class + 195 frames");
    assertTrue(lines.stream().noneMatch(line -> line.contains("(")), "no source locations");

    // JDK proxies jdk.proxy3.$Proxy305 and $Proxy306
    assertEquals(2, Collections.frequency(lines, "jdk.proxy.$Proxy.update"));
    // CGLIB proxies collapse into their target class: PatientServiceV2Impl$$SpringCGLIB$$0
    // contributes the third of these lines, PatientControllerV2$$SpringCGLIB$$0 the second one
    assertEquals(
        3,
        Collections.frequency(
            lines, "com.acme.cportal.patients.PatientServiceV2Impl.disablePatient"));
    assertEquals(
        2,
        Collections.frequency(
            lines, "com.acme.cportal.patients.PatientControllerV2.disablePatient"));

    // Reflection plumbing and generated names are gone
    assertTrue(
        lines.stream()
            .noneMatch(
                line ->
                    line.contains("MethodAccessor")
                        || line.contains("$Proxy3")
                        || line.contains("CGLIB")));
  }

  /**
   * Pins the hash of the real trace: the hash definition must stay stable across releases,
   * otherwise already registered exceptions get new hash rows after deploy. The value changes only
   * together with a deliberate change of the hash definition.
   */
  @Test
  void realTraceHash_mustStayStable() {
    assertEquals(HASH_OF_REAL_TRACE, hashOf(traceFromResource(REAL_TRACE_1)));
  }

  /**
   * In own code mode, the real traces reduce to the same own code frames and hence to the same
   * hash, although the library frame they differ in keeps its line number in the traces.
   */
  @Test
  void ownCodeMode_sameExceptionInDifferentAppRuns_mustHashTheSame() {
    ExceptionHashCalculator.Result result1 =
        calculateInOwnCodeMode(traceFromResource(REAL_TRACE_1));
    ExceptionHashCalculator.Result result2 =
        calculateInOwnCodeMode(traceFromResource(REAL_TRACE_2));

    assertEquals(result1.getExceptionHash(), result2.getExceptionHash());
    assertEquals(rendered(result1.getOwnCodeFrames()), rendered(result2.getOwnCodeFrames()));
  }

  /**
   * Pins how the real trace is converted in own code mode: of 208 frames only the 7 own code frames
   * remain, the CGLIB proxy of an own class included in none of them, and every one of them keeps
   * its line number.
   */
  @Test
  void ownCodeMode_mustKeepOnlyOwnFramesWithTheirLineNumbers() {
    ExceptionDescription trace = traceFromResource(REAL_TRACE_1);
    ExceptionHashCalculator.Result result = calculateInOwnCodeMode(trace);

    assertEquals(
        List.of(
            "com.acme.emr.common.easy_crud.easy_crud_beans."
                + "ValidationContextEx.throwIfHasErrors(ValidationContextEx.java:26)",
            "com.acme.cportal.patients.PatientServiceV2Impl.disablePatient("
                + "PatientServiceV2Impl.java:1019)",
            "com.acme.cportal.patients.PatientServiceV2Impl.disablePatient("
                + "PatientServiceV2Impl.java:922)",
            "com.acme.cportal.patients.PatientControllerV2.disablePatient("
                + "PatientControllerV2.java:143)",
            "com.acme.emr.portal.security.filter.AcmeUserToDLogFilter.doFilter("
                + "AcmeUserToDLogFilter.java:46)",
            "com.acme.emr.portal.security.filter.JwtFilterAbstract.doFilterInternal("
                + "JwtFilterAbstract.java:50)",
            "com.acme.emr.portal.security.filter.JwtExceptionHandlerFilter.doFilterInternal("
                + "JwtExceptionHandlerFilter.java:27)"),
        result.getOwnCodeFrames().get(0).stream().map(StackTraceRow::toString).toList());
    assertEquals(
        "org.summerb.validation.ValidationException\n"
            + "com.acme.emr.common.easy_crud.easy_crud_beans.ValidationContextEx.throwIfHasErrors:26\n"
            + "com.acme.cportal.patients.PatientServiceV2Impl.disablePatient:1019\n"
            + "com.acme.cportal.patients.PatientServiceV2Impl.disablePatient:922\n"
            + "com.acme.cportal.patients.PatientControllerV2.disablePatient:143\n"
            + "com.acme.emr.portal.security.filter.AcmeUserToDLogFilter.doFilter:46\n"
            + "com.acme.emr.portal.security.filter.JwtFilterAbstract.doFilterInternal:50\n"
            + "com.acme.emr.portal.security.filter.JwtExceptionHandlerFilter.doFilterInternal:27\n",
        ExceptionHashCalculatorImpl.buildOwnCodeHashSrc(
            new ExceptionDescription[] {trace}, result.getOwnCodeFrames()));
    assertEquals(HASH_OF_REAL_TRACE_IN_OWN_CODE_MODE, result.getExceptionHash());
  }

  /**
   * The reason for own code mode: another throw site in the same own method is another exception.
   */
  @Test
  void ownCodeMode_anotherThrowSiteInTheSameOwnMethod_mustChangeHash() {
    ExceptionDescription trace = traceFromResource(REAL_TRACE_1);
    trace.getStackTrace()[0].setLineNumber(31);

    assertNotEquals(
        HASH_OF_REAL_TRACE_IN_OWN_CODE_MODE, calculateInOwnCodeMode(trace).getExceptionHash());
  }

  /**
   * Every own code frame keeps its line number, not only the throw site. The accepted trade-off: in
   * the next version of the application an edit above an own code frame on the stack, here one of
   * the security filters, shifts its line and re-keys the exception, although the code of the frame
   * itself did not change.
   */
  @Test
  void ownCodeMode_anotherLineInAnyOwnCodeFrame_mustChangeHash() {
    ExceptionDescription trace = traceFromResource(REAL_TRACE_1);
    List<StackTraceRow> ownFrames = calculateInOwnCodeMode(trace).getOwnCodeFrames().get(0);
    for (StackTraceRow frame : ownFrames.subList(1, ownFrames.size())) {
      frame.setLineNumber(frame.getLineNumber() + 1000);
    }

    assertNotEquals(
        HASH_OF_REAL_TRACE_IN_OWN_CODE_MODE, calculateInOwnCodeMode(trace).getExceptionHash());
  }

  /**
   * Anything outside the own code - libraries, JDK, generated classes - must not affect the hash.
   */
  @Test
  void ownCodeMode_mustIgnoreEverythingOutsideOwnCode() {
    ExceptionDescription trace = traceFromResource(REAL_TRACE_1);
    ExceptionDescription ownFramesOnly = new ExceptionDescription();
    ownFramesOnly.setExceptionClass(trace.getExceptionClass());
    ownFramesOnly.setStackTrace(
        calculateInOwnCodeMode(trace).getOwnCodeFrames().get(0).toArray(new StackTraceRow[0]));

    assertEquals(
        HASH_OF_REAL_TRACE_IN_OWN_CODE_MODE,
        calculateInOwnCodeMode(ownFramesOnly).getExceptionHash());
  }

  /**
   * Generated frames are not own code even when their class name starts with an own base package.
   */
  @Test
  void ownCodeMode_mustIgnoreGeneratedFramesOfOwnClasses() {
    ExceptionDescription trace =
        exceptionWithFrames(
            frame("com.example.Foo$$SpringCGLIB$$0", "bar", "<generated>:-1"),
            frame("com.example.Foo$$Lambda$12/0x1a2b", "run", null),
            frame("com.example.Foo", "lambda$bar$1", "Foo.java:20"),
            frame("com.example.Foo", "bar", "Foo.java:10"));

    ExceptionHashCalculator.Result result =
        new ExceptionHashCalculatorImpl()
            .calculate(new ExceptionDescription[] {trace}, List.of("com.example."));

    assertEquals(
        List.of(
            List.of(
                "com.example.Foo.lambda$bar$1(Foo.java:20)", "com.example.Foo.bar(Foo.java:10)")),
        rendered(result.getOwnCodeFrames()));
    assertEquals(
        "com.example.TestException\ncom.example.Foo.lambda$bar$1:20\ncom.example.Foo.bar:10\n",
        ExceptionHashCalculatorImpl.buildOwnCodeHashSrc(
            new ExceptionDescription[] {trace}, result.getOwnCodeFrames()));
  }

  /**
   * The UI shows as the filtered stack trace the own code frames of the real trace, which are the
   * same 7 of the 208 frames that the hash is built from; the CGLIB proxy of an own class is not
   * among them.
   */
  @Test
  void findOwnCodeFrames_mustReturnTheFramesOfTheOwnCodeModeHash() {
    ExceptionDescription trace = traceFromResource(REAL_TRACE_1);

    List<StackTraceRow> frames =
        new ExceptionHashCalculatorImpl()
            .findOwnCodeFrames(trace, List.of(APPLICATION_BASE_PACKAGE));

    assertEquals(calculateInOwnCodeMode(trace).getOwnCodeFrames().get(0), frames);
    assertEquals(7, frames.size());
  }

  /**
   * One generated class of an own class per covered generator is not own code; neither is a frame
   * without a class name.
   */
  @Test
  void findOwnCodeFrames_mustLeaveOutGeneratedFramesOfOwnClasses() {
    List<StackTraceRow> frames = new ArrayList<>();
    for (String className :
        List.of(
            "com.acme.Foo$$EnhancerBySpringCGLIB$$8b4c2e1a",
            "com.acme.Foo$$EnhancerByCGLIB$$8b4c2e1a",
            "com.acme.Foo$$FastClassByMockitoWithCGLIB$$8b4c2e1a",
            "com.acme.Foo$$SpringCGLIB$$0",
            "com.acme.Foo$$SpringCGLIB$$FastClass$$1",
            "com.acme.Foo$$Lambda$12/0x1a2b",
            "com.acme.Foo$$Lambda/781239466",
            "com.acme.Foo$MockitoMock$123",
            "com.acme.Foo_$$_javassist_12",
            "com.acme.Foo_$$_jvst8c0_3",
            "com.acme.Foo$auxiliary$1a2b3c",
            "com.acme.Foo$Proxy30",
            "com.acme.jdk.proxy3.$Proxy306")) {
      frames.add(frame(className, "run", "<generated>:-1"));
    }
    frames.add(frame("com.acme.Foo$Callable", "call", "Foo.java:20"));
    frames.add(frame("sun.reflect.GeneratedMethodAccessor96", "invoke", null));
    frames.add(frame(null, "invoke", null));
    frames.add(
        frame(
            "org.springframework.web.servlet.DispatcherServlet",
            "doDispatch",
            "DispatcherServlet.java:1088"));
    ExceptionDescription exception = exceptionWithFrames(frames.toArray(new StackTraceRow[0]));

    assertEquals(
        List.of("com.acme.Foo$Callable.call(Foo.java:20)"),
        new ExceptionHashCalculatorImpl()
            .findOwnCodeFrames(exception, List.of(APPLICATION_BASE_PACKAGE)).stream()
                .map(StackTraceRow::toString)
                .toList());
  }

  /**
   * Returns no own code frames when there is no exception, no stack trace, or no or null packages.
   */
  @Test
  void findOwnCodeFrames_handlesNulls() {
    ExceptionHashCalculator calculator = new ExceptionHashCalculatorImpl();
    ExceptionDescription withoutFrames = new ExceptionDescription();
    ExceptionDescription withOwnFrame =
        exceptionWithFrames(frame("com.acme.Foo", "bar", "Foo.java:1"));

    assertEquals(List.of(), calculator.findOwnCodeFrames(null, List.of("com.acme.")));
    assertEquals(List.of(), calculator.findOwnCodeFrames(withoutFrames, List.of("com.acme.")));
    assertEquals(List.of(), calculator.findOwnCodeFrames(withOwnFrame, null));
    assertEquals(List.of(), calculator.findOwnCodeFrames(withOwnFrame, List.of()));
    assertEquals(1, calculator.findOwnCodeFrames(withOwnFrame, List.of("com.acme.")).size());
  }

  /**
   * Shared libraries maintained together with the application may be configured as own code too.
   * The frame the two real traces differ in is then an own code frame with its line number, so the
   * traces are two exceptions - the consequence of hashing every own code frame with its line. With
   * only {@link #APPLICATION_BASE_PACKAGE} configured they are the same exception.
   */
  @Test
  void ownCodeMode_sharedLibraryConfiguredAsOwnCode_mustRekeyWhenItsLineMoves() {
    List<String> packages = List.of(APPLICATION_BASE_PACKAGE, "org.summerb.");
    ExceptionHashCalculator.Result result1 =
        new ExceptionHashCalculatorImpl()
            .calculate(new ExceptionDescription[] {traceFromResource(REAL_TRACE_1)}, packages);
    ExceptionHashCalculator.Result result2 =
        new ExceptionHashCalculatorImpl()
            .calculate(new ExceptionDescription[] {traceFromResource(REAL_TRACE_2)}, packages);

    assertNotEquals(result1.getExceptionHash(), result2.getExceptionHash());
    List<String> ownFrames1 =
        result1.getOwnCodeFrames().get(0).stream().map(StackTraceRow::toString).toList();
    List<String> ownFrames2 =
        result2.getOwnCodeFrames().get(0).stream().map(StackTraceRow::toString).toList();
    assertTrue(
        ownFrames1.contains(
            "org.summerb.easycrud.scaffold.impl.EasyCrudServiceScaffoldedImpl.invoke(EasyCrudServiceScaffoldedImpl.java:78)"));
    assertTrue(
        ownFrames2.contains(
            "org.summerb.easycrud.scaffold.impl.EasyCrudServiceScaffoldedImpl.invoke(EasyCrudServiceScaffoldedImpl.java:67)"));
  }

  /** A frame without a line number contributes its class and method only. */
  @Test
  void ownCodeMode_frameWithoutLineNumber_mustNotGetOne() {
    ExceptionDescription trace =
        exceptionWithFrames(
            frame("com.example.Foo", "first", "Foo.java:10"),
            frame("com.example.Foo", "second", null));

    ExceptionHashCalculator.Result result =
        new ExceptionHashCalculatorImpl()
            .calculate(new ExceptionDescription[] {trace}, List.of("com.example."));

    assertEquals(
        "com.example.TestException\ncom.example.Foo.first:10\ncom.example.Foo.second\n",
        ExceptionHashCalculatorImpl.buildOwnCodeHashSrc(
            new ExceptionDescription[] {trace}, result.getOwnCodeFrames()));
  }

  /**
   * A base package ends at a package boundary: {@code com.acme.} does not cover {@code
   * com.acmeother.}, so this trace has no own code frames and is hashed the fallback way.
   */
  @Test
  void ownCodeMode_basePackage_mustEndAtPackageBoundary() {
    ExceptionDescription trace =
        exceptionWithFrames(frame("com.acmeother.Foo", "bar", "Foo.java:1"));

    ExceptionHashCalculator.Result result = calculateInOwnCodeMode(trace);

    assertEquals(List.of(), rendered(result.getOwnCodeFrames()).get(0));
    assertEquals(hashOf(trace), result.getExceptionHash());
  }

  /** Several base packages cover the own code spread over them. */
  @Test
  void ownCodeMode_severalBasePackages_mustAllCount() {
    ExceptionDescription trace =
        exceptionWithFrames(
            frame("com.first.Foo", "bar", "Foo.java:1"),
            frame("org.second.Baz", "qux", "Baz.java:2"));

    ExceptionHashCalculator.Result result =
        new ExceptionHashCalculatorImpl()
            .calculate(new ExceptionDescription[] {trace}, List.of("com.first.", "org.second."));

    assertEquals(2, result.getOwnCodeFrames().get(0).size());
  }

  /**
   * Falls back to the line-less hash when there is no own code frame, no packages, or a {@code
   * null} set of packages.
   */
  @Test
  void withoutOwnCodeFrames_mustFallBackToTheLineLessHash() {
    ExceptionDescription trace = traceFromResource(REAL_TRACE_1);

    for (List<String> packages :
        Arrays.<List<String>>asList(List.of("com.other."), List.of(), null)) {
      ExceptionHashCalculator.Result result =
          new ExceptionHashCalculatorImpl().calculate(new ExceptionDescription[] {trace}, packages);

      assertEquals(hashOf(trace), result.getExceptionHash());
      assertEquals(List.of(List.of()), rendered(result.getOwnCodeFrames()));
    }
  }

  /**
   * The mode is chosen for the whole chain: own code frames in one exception switch every exception
   * of the chain to own code mode, so an exception without own code frames contributes its class
   * only.
   */
  @Test
  void ownCodeMode_isChainedWide() {
    ExceptionDescription withOwnFrames =
        exceptionWithFrames(frame("com.example.Service", "run", "Service.java:10"));
    ExceptionDescription withoutOwnFrames =
        exceptionWithFrames(frame("lib.Internal", "boom", "Internal.java:5"));

    ExceptionHashCalculator.Result result =
        new ExceptionHashCalculatorImpl()
            .calculate(
                new ExceptionDescription[] {withOwnFrames, withoutOwnFrames},
                List.of("com.example."));

    assertEquals(
        List.of(List.of("com.example.Service.run(Service.java:10)"), List.of()),
        rendered(result.getOwnCodeFrames()));
    assertEquals(
        "com.example.TestException\ncom.example.Service.run:10\ncom.example.TestException\n",
        ExceptionHashCalculatorImpl.buildOwnCodeHashSrc(
            new ExceptionDescription[] {withOwnFrames, withoutOwnFrames},
            result.getOwnCodeFrames()));
    assertNotEquals(hashOf(withOwnFrames), result.getExceptionHash());
  }

  /** Lists the dynamic name fragments per generator and their normalized, stable forms. */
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
        // CGLIB in Spring 6+: sequential counters instead of hex ids
        Arguments.of(
            "com.foo.OrderService$$SpringCGLIB$$0.save(<generated>:-1)",
            "com.foo.OrderService.save(<generated>:-1)"),
        Arguments.of(
            "com.foo.OrderService$$SpringCGLIB$$FastClass$$1.invoke(<generated>)",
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
      "com.acme.cportal.patient_categories.PatientCategoryServiceV2Impl"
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

  /** Covers the null-safety of the hash source builder, mirroring production semantics. */
  @Test
  void buildHashSrc_handlesNulls() {
    assertEquals("", ExceptionHashCalculatorImpl.buildHashSrc(null));
    assertEquals("", ExceptionHashCalculatorImpl.buildHashSrc(new ExceptionDescription[0]));
    assertEquals("", ExceptionHashCalculatorImpl.buildHashSrc(new ExceptionDescription[] {null}));

    ExceptionDescription nullClass = new ExceptionDescription();
    assertEquals(
        "<null>\n",
        ExceptionHashCalculatorImpl.buildHashSrc(new ExceptionDescription[] {nullClass}));
  }

  /**
   * Loads a stack trace stored the way {@link StackTraceRow#toString()} renders it: the first line
   * is the exception class (optionally followed by {@code ": message"}), every other line is a
   * frame. Every frame must render back to exactly the text it was parsed from, so the fixture is
   * guaranteed to be read faithfully.
   */
  private static ExceptionDescription traceFromResource(String resourceName) {
    String text;
    try (InputStream in = ExceptionHashCalculatorImplTest.class.getResourceAsStream(resourceName)) {
      assertNotNull(in, "missing test resource: " + resourceName);
      text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }

    String[] lines = text.split("\\R");
    String header = lines[0];
    int colon = header.indexOf(':');
    ExceptionDescription ret = new ExceptionDescription();
    ret.setExceptionClass(colon < 0 ? header : header.substring(0, colon));
    ret.setMessage(colon < 0 ? null : header.substring(colon + 1));

    List<StackTraceRow> frames = new ArrayList<>();
    for (int i = 1; i < lines.length; i++) {
      String line = lines[i];
      if (line.isEmpty()) {
        continue;
      }
      int open = line.indexOf('(');
      String qualifiedMethod = line.substring(0, open);
      String location = line.substring(open + 1, line.length() - 1);
      int lastDot = qualifiedMethod.lastIndexOf('.');

      StackTraceRow row = new StackTraceRow();
      row.setClassName(qualifiedMethod.substring(0, lastDot));
      row.setMethodName(qualifiedMethod.substring(lastDot + 1));
      if (location.equals("Native method")) {
        row.setLineNumber(-2);
      } else if (!location.equals("Unknown source")) {
        int colonInLocation = location.lastIndexOf(':');
        row.setFileName(location.substring(0, colonInLocation));
        row.setLineNumber(Integer.parseInt(location.substring(colonInLocation + 1)));
      }
      assertEquals(line, row.toString(), "fixture line must render identically: " + line);
      frames.add(row);
    }
    ret.setStackTrace(frames.toArray(new StackTraceRow[0]));
    return ret;
  }

  /**
   * Returns all frames of the exception rendered by {@link StackTraceRow#toString()}, that is,
   * unnormalized.
   */
  private static String rawFrames(ExceptionDescription ex) {
    StringBuilder ret = new StringBuilder();
    for (StackTraceRow row : ex.getStackTrace()) {
      ret.append(row.toString()).append('\n');
    }
    return ret.toString();
  }

  /** Hashes the exception with {@link #APPLICATION_BASE_PACKAGE} configured as the own code. */
  private static ExceptionHashCalculator.Result calculateInOwnCodeMode(ExceptionDescription ex) {
    return new ExceptionHashCalculatorImpl()
        .calculate(new ExceptionDescription[] {ex}, List.of(APPLICATION_BASE_PACKAGE));
  }

  private static List<List<String>> rendered(List<List<StackTraceRow>> framesPerException) {
    return framesPerException.stream()
        .map(frames -> frames.stream().map(StackTraceRow::toString).toList())
        .toList();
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
            "com.acme.cportal.patient_categories.PatientCategoryServiceV2Impl",
            "getCategoriesByPatientId",
            "PatientCategoryServiceV2Impl.java:112"));

    ExceptionDescription ret = new ExceptionDescription();
    ret.setExceptionClass("org.summerb.easycrud.exceptions.EntityNotFoundException");
    ret.setMessage("Entity not found, code = term.patient, id = 0");
    ret.setStackTrace(frames.toArray(new StackTraceRow[0]));
    return ret;
  }

  /**
   * Builds a stack trace frame from the given location.
   *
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

  /**
   * Computes the production hash via {@link ExceptionHashCalculatorImpl#calculateExceptionHash}.
   */
  private static String hashOf(ExceptionDescription ex) {
    return new ExceptionHashCalculatorImpl()
        .calculateExceptionHash(new ExceptionDescription[] {ex});
  }
}
