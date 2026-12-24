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
   * Builds the exception hash source the fallback way, which is the normalized exception class
   * followed by one normalized {@code class.method} line per stack trace row (see {@link
   * #stripDynamicNameFragments(String)}), with every element terminated by a line break so that
   * elements cannot blend into each other.
   *
   * <p>Messages and source locations are excluded. A message carries run-specific data. The source
   * location of a frame changes from one version of the application to the next as soon as code is
   * added or removed above it in the same file (and is missing when the class was loaded without
   * debug info) while the frame still denotes the same code, so including it would register the
   * same exception as two different ones in two versions of the application.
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
      appendExceptionClass(ret, ex);
      appendFrames(ret, ex.getStackTrace());
    }
    return ret.toString();
  }

  /** Appends the rows of the stack trace which take part in the hash. */
  private static void appendFrames(StringBuilder ret, StackTraceRow[] stackTrace) {
    if (stackTrace == null) {
      return;
    }
    for (StackTraceRow row : stackTrace) {
      if (row != null && !isReflectionPlumbingFrame(row)) {
        ret.append(frameHashSrc(row)).append('\n');
      }
    }
  }

  /**
   * Builds the own code frames of every exception of the chain, for the own code mode hash.
   *
   * @return for every non-null exception of the chain, in order, the result of {@link
   *     #findOwnCodeFrames(ExceptionDescription, List)}
   */
  private List<List<StackTraceRow>> ownCodeFramesOfEach(
      ExceptionDescription[] exceptionsChain, List<String> ownCodePackages) {
    List<List<StackTraceRow>> ret = new ArrayList<>();
    if (exceptionsChain == null) {
      return ret;
    }
    for (ExceptionDescription ex : exceptionsChain) {
      if (ex != null) {
        ret.add(findOwnCodeFrames(ex, ownCodePackages));
      }
    }
    return ret;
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

  /**
   * Generated and reflection plumbing frames are not own code even when their class name starts
   * with an own base package, because a CGLIB proxy of an own class still calls into the own class,
   * which has its own frame.
   */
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

  /**
   * Builds the exception hash source the own code mode way, which is the normalized exception class
   * followed by its own code frames only, each as {@code class.method:line} and terminated with a
   * line break (a frame without a line number contributes its class and method only).
   *
   * <p>Every own code frame keeps its line number, not just the throw site. Line numbers do not
   * change when the same version is redeployed, only with a new version of the application. The
   * accepted price is that in a new version any edit above such a frame in the same file, even an
   * unrelated one, shifts its line and re-keys every exception whose stack passes through it, e.g.
   * through a security filter. Inside dependencies nothing like that matters, as they are not part
   * of the hash at all.
   *
   * @param ownCodeFrames own code frames per exception of the chain, as in {@link
   *     ExceptionHashCalculator.Result#getOwnCodeFrames()}
   */
  static String buildOwnCodeHashSrc(
      ExceptionDescription[] exceptionsChain, List<List<StackTraceRow>> ownCodeFrames) {
    StringBuilder ret = new StringBuilder();
    int exceptionIndex = 0;
    for (ExceptionDescription ex : exceptionsChain) {
      if (ex == null) {
        continue;
      }
      appendExceptionClass(ret, ex);
      for (StackTraceRow frame : ownCodeFrames.get(exceptionIndex++)) {
        ret.append(frameHashSrc(frame));
        if (frame.getLineNumber() > 0) {
          ret.append(':').append(frame.getLineNumber());
        }
        ret.append('\n');
      }
    }
    return ret.toString();
  }

  private static void appendExceptionClass(StringBuilder ret, ExceptionDescription ex) {
    String exClass = ex.getExceptionClass();
    ret.append(exClass != null ? stripDynamicNameFragments(exClass) : "<null>").append('\n');
  }

  /**
   * Returns the frame's contribution to the hash, which is the class and method without the source
   * location {@link StackTraceRow#toString()} renders (nulls are rendered as {@code "null"} as
   * well).
   */
  private static String frameHashSrc(StackTraceRow row) {
    String ret = row.getClassName() + "." + row.getMethodName();
    return stripDynamicNameFragments(ret);
  }

  private static boolean isReflectionPlumbingFrame(StackTraceRow row) {
    String className = row.getClassName();
    return className != null && REFLECTION_PLUMBING_CLASS_PATTERN.matcher(className).matches();
  }

  @Override
  public String calculateExceptionHash(ExceptionDescription[] exceptionsChain) {
    return calculate(exceptionsChain, List.of()).getExceptionHash();
  }

  @Override
  public Result calculate(ExceptionDescription[] exceptionsChain, List<String> ownCodePackages) {
    List<List<StackTraceRow>> ownCodeFrames = ownCodeFramesOfEach(exceptionsChain, ownCodePackages);
    String hashSrc =
        ownCodeFrames.stream().anyMatch(frames -> !frames.isEmpty())
            ? buildOwnCodeHashSrc(exceptionsChain, ownCodeFrames)
            : buildHashSrc(exceptionsChain);
    Result ret = new Result();
    ret.setExceptionHash(sha256Hex(hashSrc));
    ret.setOwnCodeFrames(ownCodeFrames);
    return ret;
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
