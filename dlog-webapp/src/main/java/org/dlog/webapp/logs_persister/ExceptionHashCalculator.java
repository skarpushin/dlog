package org.dlog.webapp.logs_persister;

import org.dlog.shared.dto.ExceptionDescription;

/**
 * Computes the stable hash used to register exceptions.
 *
 * <p>The hash covers exception classes and stack trace rows only - messages are deliberately
 * excluded. Dynamic, run-specific fragments of generated class names (reflection accessor counters,
 * proxy counters, lambda and hidden class ids, bytecode library enhancer suffixes) are normalized
 * away, so logically identical exceptions produce the same hash in every JVM run.
 */
public interface ExceptionHashCalculator {

  /**
   * Calculates the hash of the given exceptions chain.
   *
   * @param exceptionsChain exceptions chain, may be {@code null} or empty - the hash of the empty
   *     source is returned; callers decide whether an event without exceptions is persisted at all
   * @return lowercase SHA-256 hex of the normalized exceptions chain
   */
  String calculateExceptionHash(ExceptionDescription[] exceptionsChain);
}
