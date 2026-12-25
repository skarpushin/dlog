package org.dlog.webapp.logs_persister.impl;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.logs_persister.ExceptionHashCalculator;

/**
 * Default {@link ExceptionHashCalculator} which computes lowercase SHA-256 hex over the exceptions
 * chain, following the hash definition documented on the interface.
 *
 * <p>Extracted from the persistence service so the hash definition has a single dedicated home; it
 * must stay byte-stable across releases, otherwise already registered exceptions would get new hash
 * rows after deploy. JDK reflection accessor frames are excluded because their shape depends on the
 * runtime's reflection strategy; changing this normalization may intentionally change hashes for
 * exceptions whose traces contain those frames.
 */
public class ExceptionHashCalculatorImpl implements ExceptionHashCalculator {

  /**
   * Stripping rules for dynamic, run-specific fragments of generated class names. Each rule is
   * applied in order; rules with a group reference keep the stable part of the name, rules with an
   * empty replacement drop the unstable part entirely.
   *
   * <p>The covered generators are JDK reflection accessor stubs ({@code Generated*Accessor}
   * counters), JDK dynamic proxies ({@code jdk.proxyN} module counters and {@code $ProxyN} class
   * counters), lambda and hidden class identity fragments ({@code $$Lambda$N/0x...}, {@code /0x...}
   * addresses, JDK 8 identity hashes), CGLIB/Spring-CGLIB/Mockito-with-CGLIB enhancer and fast
   * classes, Mockito subclass mocks, Javassist proxies, and ByteBuddy auxiliary types.
   */
  private static final Pattern[] DYNAMIC_NAME_PATTERNS = {
    // JDK reflection accessor stubs (JDK 8: sun.reflect; JDK 9+: jdk.internal.reflect):
    // GeneratedMethodAccessor96, GeneratedConstructorAccessor7,
    // GeneratedSerializationConstructorAccessor2, GeneratedExceptionAccessor11
    Pattern.compile("((?:jdk\\.internal|sun)\\.reflect\\.Generated\\w*Accessor)\\d+"),
    // JDK 9+ dynamically resolved proxy module counter: jdk.proxy3.$Proxy306
    Pattern.compile("(jdk\\.proxy)\\d+"),
    // JDK dynamic proxies in any host package: com.sun.proxy.$Proxy30, jdk.proxy3.$Proxy306
    Pattern.compile("(\\$Proxy)\\d+"),
    // Lambdas of all JDK generations: Foo$$Lambda$12/0x1a2b (JDK 9-17), Foo$$Lambda/0x1a2b
    // (JDK 18+), Foo$$Lambda$12/781239466 (JDK 8 identity hash)
    Pattern.compile("(\\$\\$Lambda)(?:\\$\\d+)?(?:/0x[0-9a-fA-F]+)?(?:/\\d+)?"),
    // Hidden class memory address suffix: LambdaForm$MH/0x00007f0d480a9c18
    Pattern.compile("/0x[0-9a-fA-F]+"),
    // CGLIB enhancers/fast classes (plain, Spring-flavored, legacy Mockito-with-CGLIB):
    // Foo$$EnhancerBySpringCGLIB$$8b4c2e1a, Foo$$FastClassByCGLIB$$8b4c2e1a
    Pattern.compile("\\$\\$(?:Enhancer|FastClass)By(?:Spring|MockitoWith)?CGLIB\\$\\$[0-9a-fA-F]+"),
    // Spring 6+ enhancers/fast classes: Foo$$SpringCGLIB$$0, Foo$$SpringCGLIB$$FastClass$$1
    Pattern.compile("\\$\\$SpringCGLIB\\$\\$(?:FastClass\\$\\$)?\\d+"),
    // Mockito subclass mocks: Foo$MockitoMock$123
    Pattern.compile("(\\$MockitoMock\\$)\\d+"),
    // Javassist proxies: Foo_$$_javassist_12, Foo_$$_jvst8c0_3
    Pattern.compile("_\\$\\$_(?:javassist|jvst[0-9a-fA-F]*)_\\d+"),
    // ByteBuddy auxiliary types: Foo$auxiliary$1a2b3c
    Pattern.compile("(\\$auxiliary\\$)[0-9a-zA-Z]+"),
  };

  private static final String[] DYNAMIC_NAME_REPLACEMENTS = {
    "$1", "$1", Matcher.quoteReplacement("$Proxy"), "$1", "", "", "", "$1", "", "$1",
  };

  private static final Pattern REFLECTION_PLUMBING_CLASS_PATTERN =
      Pattern.compile(
          "^(?:jdk\\.internal\\.reflect|sun\\.reflect)\\.(?:"
              + "NativeMethodAccessorImpl|NativeConstructorAccessorImpl|"
              + "DelegatingMethodAccessorImpl|DelegatingConstructorAccessorImpl|"
              + "Generated\\w*Accessor\\d*|"
              + "DirectMethodHandleAccessor(?:\\$NativeAccessor)?|"
              + "DirectConstructorHandleAccessor(?:\\$NativeAccessor)?)$");

  /**
   * Strips dynamic, run-specific fragments (counters, random ids, memory addresses) from generated
   * class names so that logically identical stack traces produce the same exception hash. Plain
   * (non-generated) names are returned unchanged.
   */
  static String stripDynamicNameFragments(String name) {
    String ret = name;
    for (int i = 0; i < DYNAMIC_NAME_PATTERNS.length; i++) {
      ret = DYNAMIC_NAME_PATTERNS[i].matcher(ret).replaceAll(DYNAMIC_NAME_REPLACEMENTS[i]);
    }
    return ret;
  }

  /**
   * Builds the exception hash source: the normalized exception class followed by the normalized
   * stack trace rows of every exception of the chain, without messages (see {@link
   * #stripDynamicNameFragments(String)}). Without the normalization two logically equal exceptions
   * would hash differently whenever their stack traces pass through generated classes with
   * different per-run counters.
   */
  static String buildHashSrc(ExceptionDescription[] exceptionsChain) {
    StringBuilder ret = new StringBuilder();
    if (exceptionsChain == null) {
      return ret.toString();
    }
    for (ExceptionDescription ex : exceptionsChain) {
      if (ex == null) {
        continue;
      }
      String exClass = ex.getExceptionClass();
      ret.append(stripDynamicNameFragments(exClass != null ? exClass : "<null>"));
      appendFrames(ret, ex.getStackTrace());
    }
    return ret.toString();
  }

  /**
   * Appends the rows of the stack trace which take part in the hash, each one as {@link
   * StackTraceRow#toString()} renders it.
   */
  private static void appendFrames(StringBuilder ret, StackTraceRow[] stackTrace) {
    if (stackTrace == null) {
      return;
    }
    for (StackTraceRow row : stackTrace) {
      if (row != null && !isReflectionPlumbingFrame(row)) {
        ret.append(stripDynamicNameFragments(row.toString()));
      }
    }
  }

  @Override
  public List<StackTraceRow> findOwnCodeFrames(
      ExceptionDescription exception, List<String> ownCodePackages) {
    List<StackTraceRow> ret = new ArrayList<>();
    if (exception == null
        || exception.getStackTrace() == null
        || ownCodePackages == null
        || ownCodePackages.isEmpty()) {
      return ret;
    }
    for (StackTraceRow row : exception.getStackTrace()) {
      if (row != null && isOwnCodeFrame(row, ownCodePackages)) {
        ret.add(row);
      }
    }
    return ret;
  }

  private static boolean isOwnCodeFrame(StackTraceRow row, List<String> ownCodePackages) {
    String className = row.getClassName();
    return className != null
        && ownCodePackages.stream().anyMatch(className::startsWith)
        && !isReflectionPlumbingFrame(row)
        && !isGeneratedClass(className);
  }

  /**
   * Returns true if the class name carries one of the run-specific fragments that {@link
   * #stripDynamicNameFragments(String)} removes.
   */
  private static boolean isGeneratedClass(String className) {
    return !stripDynamicNameFragments(className).equals(className);
  }

  private static boolean isReflectionPlumbingFrame(StackTraceRow row) {
    String className = row.getClassName();
    return className != null && REFLECTION_PLUMBING_CLASS_PATTERN.matcher(className).matches();
  }

  @Override
  public String calculateExceptionHash(ExceptionDescription[] exceptionsChain) {
    return sha256Hex(buildHashSrc(exceptionsChain));
  }

  private static String sha256Hex(String hashSrc) {
    try {
      // Compute SHA-256 hash hex
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] digest = md.digest(hashSrc.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder(digest.length * 2);
      for (byte b : digest) {
        String h = Integer.toHexString(b & 0xFF);
        if (h.length() == 1) hex.append('0');
        hex.append(h);
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new RuntimeException("Failed to calculate exception hash", e);
    }
  }
}
