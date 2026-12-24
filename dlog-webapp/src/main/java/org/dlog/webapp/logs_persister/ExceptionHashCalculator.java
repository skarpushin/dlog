package org.dlog.webapp.logs_persister;

import java.util.List;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.StackTraceRow;

/**
 * Computes the stable hash used to register exceptions.
 *
 * <p>The hash covers exception classes and stack trace rows only; messages are deliberately
 * excluded. Dynamic, run-specific fragments of generated class names (reflection accessor counters,
 * proxy counters, lambda and hidden class ids, bytecode library enhancer suffixes) are normalized
 * away, so logically identical exceptions produce the same hash in every JVM run.
 *
 * <p>There are two ways the rows are taken into account, in the spirit of a debugger hiding library
 * frames:
 *
 * <ul>
 *   <li>In own code mode the stack trace contains frames of the configured own code base packages.
 *       Only those frames are hashed, each with its line number, so another line anywhere in the
 *       own code is another exception while anything happening inside dependencies does not matter.
 *   <li>In the fallback mode there are no own code frames at all. All frames are hashed by class
 *       and method only, without source locations: those change on every recompile while the frame
 *       still denotes the same code.
 * </ul>
 *
 * <p>The decision which frames are own code is made here only, and the filtered stack trace served
 * to the UI comes from {@link #findOwnCodeFrames} too.
 */
public interface ExceptionHashCalculator {

  /** The hash of an exceptions chain together with the own code frames found in it. */
  class Result {
    private String exceptionHash;
    private List<List<StackTraceRow>> ownCodeFrames;

    public String getExceptionHash() {
      return exceptionHash;
    }

    public void setExceptionHash(String exceptionHash) {
      this.exceptionHash = exceptionHash;
    }

    public List<List<StackTraceRow>> getOwnCodeFrames() {
      return ownCodeFrames;
    }

    public void setOwnCodeFrames(List<List<StackTraceRow>> ownCodeFrames) {
      this.ownCodeFrames = ownCodeFrames;
    }
  }

  /**
   * Calculates the hash of the given exceptions chain the fallback way, see the class comment.
   *
   * @param exceptionsChain exceptions chain, may be {@code null} or empty, in which case the hash
   *     of the empty source is returned; callers decide whether an event without exceptions is
   *     persisted at all
   * @return lowercase SHA-256 hex of the normalized exceptions chain
   */
  String calculateExceptionHash(ExceptionDescription[] exceptionsChain);

  /**
   * Calculates the hash of the given exceptions chain.
   *
   * @param ownCodePackages base packages of the own code, as returned by {@link
   *     OwnCodePackages#get()}; empty or {@code null} means the fallback way
   * @return the hash and, for every non-null exception of the chain in order, the frames that
   *     belong to the own code packages - empty lists where an exception has none
   */
  Result calculate(ExceptionDescription[] exceptionsChain, List<String> ownCodePackages);

  /**
   * Finds the frames of the exception's stack trace which belong to the own code packages, for the
   * filtered stack trace the UI shows, see {@link TraceEventsEnricher}.
   *
   * @param exception the exception; {@code null} or without a stack trace means no own code frames
   * @param ownCodePackages base packages of the own code, see {@link #calculate}
   * @return the frames in stack trace order; empty when the exception has none
   */
  List<StackTraceRow> findOwnCodeFrames(
      ExceptionDescription exception, List<String> ownCodePackages);
}
