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
 * fragments of generated class names, or in the frames through which the JDK reflects into a
 * method, must produce the same hash, otherwise two logically identical exceptions would be
 * registered as two distinct exceptions just because the JVM assigned different counters this time.
 * Everything else is part of the hash, the source location of every frame included, so another
 * throw site is another exception, and so is another root cause behind the same own code.
 *
 * <p>In the issue scenario, one trace passes through {@code
 * jdk.internal.reflect.GeneratedMethodAccessor96} while another one (from a different JVM run)
 * passes through {@code GeneratedMethodAccessor93}; all other frames are equal, so the hashes must
 * be equal too.
 *
 * <p>Runs without any database: exercises {@link ExceptionHashCalculatorImpl#buildHashSrc} and
 * {@link ExceptionHashCalculatorImpl#stripDynamicNameFragments} directly, and {@link
 * ExceptionHashCalculator#findOwnCodeFrames} for the filtered stack trace the UI shows.
 */
class ExceptionHashCalculatorImplTest {

  /**
   * Real stack traces of the same exception recorded in two app runs, see the tests using them. The
   * application's package and its class names are anonymized in the fixtures.
   */
  private static final String REAL_TRACE_1 = "exception-hash/validation-exception-trace-1.txt";

  private static final String REAL_TRACE_2 = "exception-hash/validation-exception-trace-2.txt";

  /**
   * Holds the SHA-256 of the normalized stack trace of {@link #REAL_TRACE_1}, which pins the hash
   * definition.
   */
  private static final String HASH_OF_REAL_TRACE =
      "3d4e221a670f1c3e1361170669414587657fa48961319cd384a12da04aab65b6";

  /** Holds the own base package of the application in which the real traces were recorded. */
  private static final String APPLICATION_BASE_PACKAGE = "com.acme.";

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
   * The source location is part of the hash: another throw site in the same method is another
   * exception, in the own code and in a dependency alike.
   */
  @Test
  void anotherLineNumberInAFrame_mustChangeHash() {
    // GIVEN
    ExceptionDescription trace =
        exceptionWithFrames(
            frame("com.example.Service", "run", "Service.java:10"),
            frame("lib.Internal", "boom", "Internal.java:5"));
    ExceptionDescription otherThrowSite =
        exceptionWithFrames(
            frame("com.example.Service", "run", "Service.java:11"),
            frame("lib.Internal", "boom", "Internal.java:5"));
    ExceptionDescription otherLineInDependency =
        exceptionWithFrames(
            frame("com.example.Service", "run", "Service.java:10"),
            frame("lib.Internal", "boom", "Internal.java:6"));

    // WHEN
    String hash = hashOf(trace);
    String otherThrowSiteHash = hashOf(otherThrowSite);
    String otherLineInDependencyHash = hashOf(otherLineInDependency);

    // THEN
    assertNotEquals(hash, otherThrowSiteHash);
    assertNotEquals(hash, otherLineInDependencyHash);
  }

  /**
   * A frame contributes its whole source location, so the same class is told apart from its build
   * without debug information, and from the same line in another file.
   */
  @Test
  void sourceFileAndMissingSourceLocation_mustChangeHash() {
    // GIVEN
    ExceptionDescription trace =
        exceptionWithFrames(frame("com.example.Service", "run", "Service.java:10"));
    ExceptionDescription noDebugInfo =
        exceptionWithFrames(frame("com.example.Service", "run", null));
    ExceptionDescription otherSourceFile =
        exceptionWithFrames(frame("com.example.Service", "run", "Service.kt:10"));

    // WHEN
    String hash = hashOf(trace);
    String noDebugInfoHash = hashOf(noDebugInfo);
    String otherSourceFileHash = hashOf(otherSourceFile);

    // THEN
    assertNotEquals(hash, noDebugInfoHash);
    assertNotEquals(hash, otherSourceFileHash);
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
   * {@code cd.E.n} would read the same as {@code dlogit.A.mc} followed by {@code d.E.n} if a frame
   * did not end with the parenthesis of its source location.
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
   * was recorded in two app runs (02:00 and 09:15). The raw traces differ in two ways, neither of
   * which changes the nature of the exception:
   *
   * <ul>
   *   <li>generated accessor counters: {@code GeneratedMethodAccessor129} in one trace, {@code
   *       GeneratedMethodAccessor986} and {@code GeneratedMethodAccessor762} in the other;
   *   <li>reflection strategy: {@code NativeMethodAccessorImpl} frames in one trace instead of
   *       {@code GeneratedMethodAccessor} frames in the other.
   * </ul>
   *
   * <p>The two app runs were of two versions of the application, which also differ in the line of
   * one library frame. That line is part of the hash (see {@link
   * #anotherLineInALibraryFrame_mustChangeHash()}), so it is aligned here. Both traces must then
   * convert to the same hash source and hence to the same hash.
   */
  @Test
  void sameExceptionInDifferentAppRuns_mustHashTheSame() {
    // GIVEN
    ExceptionDescription trace1 = traceFromResource(REAL_TRACE_1);
    ExceptionDescription trace2 = traceFromResource(REAL_TRACE_2);
    frameOf(trace2, "org.summerb.easycrud.scaffold.impl.EasyCrudServiceScaffoldedImpl", "invoke")
        .setLineNumber(78);

    // Precondition: the raw traces are not identical
    assertNotEquals(rawFrames(trace1), rawFrames(trace2));

    // WHEN
    String hash1 = hashOf(trace1);
    String hash2 = hashOf(trace2);

    // THEN
    assertEquals(srcOf(trace1), srcOf(trace2));
    assertEquals(hash1, hash2);
  }

  /**
   * The source location of every frame is part of the hash. The two real traces differ in the line
   * of one library frame, so they are two exceptions: an exception is registered anew when a new
   * version of the application moves the line of a frame on its stack trace.
   */
  @Test
  void anotherLineInALibraryFrame_mustChangeHash() {
    // GIVEN
    ExceptionDescription trace1 = traceFromResource(REAL_TRACE_1);
    ExceptionDescription trace2 = traceFromResource(REAL_TRACE_2);

    // WHEN
    String hash1 = hashOf(trace1);
    String hash2 = hashOf(trace2);

    // THEN
    assertNotEquals(hash1, hash2);
  }

  /**
   * The reason the whole stack trace is hashed: the own code fails through other methods of a
   * dependency, that is, for another root cause. The frames of the own code are the same, the
   * frames of the dependency are not, so the two are two exceptions.
   */
  @Test
  void anotherRootCauseBehindTheSameOwnCode_mustChangeHash() {
    // GIVEN the real trace, and the same own code failing through other methods of the library
    ExceptionDescription trace = traceFromResource(REAL_TRACE_1);
    ExceptionDescription otherRootCause = traceFromResource(REAL_TRACE_1);
    StackTraceRow[] otherFrames = otherRootCause.getStackTrace();
    otherFrames[1] =
        frame(
            "org.summerb.easycrud.validation.EasyCrudValidationStrategyAbstract",
            "validateForCreate",
            "EasyCrudValidationStrategyAbstract.java:60");
    otherFrames[2] =
        frame(
            "org.summerb.easycrud.wireTaps.EasyCrudWireTapValidationImpl",
            "beforeCreate",
            "EasyCrudWireTapValidationImpl.java:40");

    // WHEN
    String hash = hashOf(trace);
    String otherHash = hashOf(otherRootCause);

    // THEN the own code path is the same, and the exceptions are not
    assertEquals(rendered(ownCodeFramesOf(trace)), rendered(ownCodeFramesOf(otherRootCause)));
    assertNotEquals(hash, otherHash);
  }

  /**
   * Pins how the real trace is converted into the hash source: every frame as Java prints it, with
   * reflection plumbing frames dropped and generated names stripped of their run-specific
   * fragments. Of the 208 raw frames, 13 reflection plumbing frames are left out.
   */
  @Test
  void realTrace_mustConvertToNormalizedStackTrace() {
    // GIVEN
    ExceptionDescription trace = traceFromResource(REAL_TRACE_1);

    // WHEN
    List<String> frames = framesOfHashSrc(trace);

    // THEN the top of the trace, including the frames the two real traces differ in
    assertEquals(
        List.of(
            "com.acme.emr.common.easy_crud.easy_crud_beans.ValidationContextEx.throwIfHasErrors(ValidationContextEx.java:26)",
            "org.summerb.easycrud.validation.EasyCrudValidationStrategyAbstract.validateForUpdate(EasyCrudValidationStrategyAbstract.java:77)",
            "org.summerb.easycrud.wireTaps.EasyCrudWireTapValidationImpl.beforeUpdate(EasyCrudWireTapValidationImpl.java:54)",
            "org.summerb.easycrud.wireTaps.EasyCrudWireTapDelegatingImpl.beforeUpdate(EasyCrudWireTapDelegatingImpl.java:143)",
            "org.summerb.easycrud.impl.EasyCrudServiceImpl.update(EasyCrudServiceImpl.java:251)",
            "java.lang.reflect.Method.invoke(Method.java:568)",
            "org.summerb.easycrud.scaffold.impl.EasyCrudServiceScaffoldedImpl$CallableMethodEasyCrudServiceImpl.call(EasyCrudServiceScaffoldedImpl.java:120)",
            "org.summerb.easycrud.scaffold.impl.EasyCrudServiceScaffoldedImpl.invoke(EasyCrudServiceScaffoldedImpl.java:78)",
            "jdk.proxy.$Proxy.update(Unknown source)",
            "java.lang.reflect.Method.invoke(Method.java:568)"),
        frames.subList(0, 10));
    assertEquals(195, frames.size());

    // JDK proxies jdk.proxy3.$Proxy305 and $Proxy306
    assertEquals(2, Collections.frequency(frames, "jdk.proxy.$Proxy.update(Unknown source)"));
    // CGLIB proxies collapse into their target class: PatientServiceV2Impl$$SpringCGLIB$$0 and
    // PatientControllerV2$$SpringCGLIB$$0
    assertTrue(
        frames.contains(
            "com.acme.cportal.patients.PatientServiceV2Impl.disablePatient(<generated>:-1)"));
    assertTrue(
        frames.contains(
            "com.acme.cportal.patients.PatientControllerV2.disablePatient(<generated>:-1)"));

    // Reflection plumbing and generated names are gone
    assertTrue(
        frames.stream()
            .noneMatch(
                frame ->
                    frame.contains("MethodAccessor")
                        || frame.contains("$Proxy3")
                        || frame.contains("CGLIB")));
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
   * The UI shows as the filtered stack trace the own code frames of the real trace: 7 of its 208
   * frames, each with its line number. The CGLIB proxy of an own class is not among them.
   */
  @Test
  void findOwnCodeFrames_mustReturnTheOwnCodeFramesOfTheRealTrace() {
    // GIVEN
    ExceptionDescription trace = traceFromResource(REAL_TRACE_1);

    // WHEN
    List<StackTraceRow> frames =
        new ExceptionHashCalculatorImpl()
            .findOwnCodeFrames(trace, List.of(APPLICATION_BASE_PACKAGE));

    // THEN
    assertEquals(
        List.of(
            "com.acme.emr.common.easy_crud.easy_crud_beans.ValidationContextEx.throwIfHasErrors(ValidationContextEx.java:26)",
            "com.acme.cportal.patients.PatientServiceV2Impl.disablePatient(PatientServiceV2Impl.java:1019)",
            "com.acme.cportal.patients.PatientServiceV2Impl.disablePatient(PatientServiceV2Impl.java:922)",
            "com.acme.cportal.patients.PatientControllerV2.disablePatient(PatientControllerV2.java:143)",
            "com.acme.emr.portal.security.filter.AcmeUserToDLogFilter.doFilter(AcmeUserToDLogFilter.java:46)",
            "com.acme.emr.portal.security.filter.JwtFilterAbstract.doFilterInternal(JwtFilterAbstract.java:50)",
            "com.acme.emr.portal.security.filter.JwtExceptionHandlerFilter.doFilterInternal(JwtExceptionHandlerFilter.java:27)"),
        rendered(frames));
  }

  /**
   * One generated class of an own class per covered generator is not own code; neither is a frame
   * without a class name.
   */
  @Test
  void findOwnCodeFrames_mustLeaveOutGeneratedFramesOfOwnClasses() {
    // GIVEN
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

    // WHEN
    List<StackTraceRow> ownCodeFrames =
        new ExceptionHashCalculatorImpl()
            .findOwnCodeFrames(exception, List.of(APPLICATION_BASE_PACKAGE));

    // THEN
    assertEquals(List.of("com.acme.Foo$Callable.call(Foo.java:20)"), rendered(ownCodeFrames));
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
   * A base package ends at a package boundary: {@code com.acme.} does not cover {@code
   * com.acmeother.}, so this trace has no own code frames.
   */
  @Test
  void findOwnCodeFrames_basePackage_mustEndAtPackageBoundary() {
    // GIVEN
    ExceptionDescription trace =
        exceptionWithFrames(frame("com.acmeother.Foo", "bar", "Foo.java:1"));

    // WHEN
    List<StackTraceRow> ownCodeFrames =
        new ExceptionHashCalculatorImpl()
            .findOwnCodeFrames(trace, List.of(APPLICATION_BASE_PACKAGE));

    // THEN
    assertEquals(List.of(), rendered(ownCodeFrames));
  }

  /** Several base packages cover the own code spread over them. */
  @Test
  void findOwnCodeFrames_severalBasePackages_mustAllCount() {
    // GIVEN
    ExceptionDescription trace =
        exceptionWithFrames(
            frame("com.first.Foo", "bar", "Foo.java:1"),
            frame("org.second.Baz", "qux", "Baz.java:2"),
            frame("lib.Internal", "boom", "Internal.java:3"));

    // WHEN
    List<StackTraceRow> ownCodeFrames =
        new ExceptionHashCalculatorImpl()
            .findOwnCodeFrames(trace, List.of("com.first.", "org.second."));

    // THEN
    assertEquals(
        List.of("com.first.Foo.bar(Foo.java:1)", "org.second.Baz.qux(Baz.java:2)"),
        rendered(ownCodeFrames));
  }

  /**
   * Shared libraries maintained together with the application may be configured as own code too:
   * the frames of the EasyCrud library then count as own code next to the frames of the
   * application. The own code frames come first in the trace, as its throw site is in the own code.
   */
  @Test
  void findOwnCodeFrames_sharedLibraryConfiguredAsOwnCode_mustCountItsFrames() {
    // GIVEN
    ExceptionDescription trace = traceFromResource(REAL_TRACE_1);
    List<String> packages = List.of(APPLICATION_BASE_PACKAGE, "org.summerb.");

    // WHEN
    List<String> ownCodeFrames =
        rendered(new ExceptionHashCalculatorImpl().findOwnCodeFrames(trace, packages));

    // THEN 7 frames of the application and 6 of the library
    assertEquals(13, ownCodeFrames.size());
    assertEquals(
        "com.acme.emr.common.easy_crud.easy_crud_beans.ValidationContextEx.throwIfHasErrors(ValidationContextEx.java:26)",
        ownCodeFrames.get(0));
    assertTrue(
        ownCodeFrames.contains(
            "org.summerb.easycrud.scaffold.impl.EasyCrudServiceScaffoldedImpl$CallableMethodEasyCrudServiceImpl.call(EasyCrudServiceScaffoldedImpl.java:120)"));
    assertTrue(
        ownCodeFrames.contains(
            "org.summerb.easycrud.scaffold.impl.EasyCrudServiceScaffoldedImpl.invoke(EasyCrudServiceScaffoldedImpl.java:78)"));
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
        "<null>", ExceptionHashCalculatorImpl.buildHashSrc(new ExceptionDescription[] {nullClass}));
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

  /** Returns the first frame of the exception's stack trace with the given class and method. */
  private static StackTraceRow frameOf(
      ExceptionDescription ex, String className, String methodName) {
    for (StackTraceRow row : ex.getStackTrace()) {
      if (className.equals(row.getClassName()) && methodName.equals(row.getMethodName())) {
        return row;
      }
    }
    throw new AssertionError("no frame " + className + "." + methodName + " in the trace");
  }

  /**
   * Returns the frames of the hash source of the exception, one string per frame, as they follow
   * each other in the source. The source starts with the exception class, and every frame ends with
   * the parenthesis of its source location, so the source splits right after each parenthesis.
   */
  private static List<String> framesOfHashSrc(ExceptionDescription ex) {
    String src = srcOf(ex);
    assertTrue(src.startsWith(ex.getExceptionClass()), src);
    String[] elements = src.substring(ex.getExceptionClass().length()).split("(?<=\\))", -1);
    return Arrays.asList(elements).subList(0, elements.length - 1);
  }

  /**
   * Returns the own code frames of the exception, as the UI filter finds them for the application.
   */
  private static List<StackTraceRow> ownCodeFramesOf(ExceptionDescription ex) {
    return new ExceptionHashCalculatorImpl()
        .findOwnCodeFrames(ex, List.of(APPLICATION_BASE_PACKAGE));
  }

  /** Returns the frames rendered by {@link StackTraceRow#toString()}, with their line numbers. */
  private static List<String> rendered(List<StackTraceRow> frames) {
    return frames.stream().map(StackTraceRow::toString).toList();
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
