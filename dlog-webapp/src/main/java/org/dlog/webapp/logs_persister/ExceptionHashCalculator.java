package org.dlog.webapp.logs_persister;

import java.util.List;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.StackTraceRow;

/**
 * Computes the stable hash used to register exceptions.
 *
 * <p>The hash is calculated over the whole exceptions chain: the class of every exception followed
 * by every row of its stack trace, each row with its class, method and source location. Messages
 * are left out because a message carries the data of one particular run. The same exception must
 * get the same hash in every run of the application, so the rows which differ from run to run
 * although the exception is the same are normalized. The rows through which the JDK calls a method
 * by reflection are left out, and generated class names (reflection accessors, proxies, lambdas,
 * classes of bytecode enhancers) lose their run-specific counters, ids and addresses. As the source
 * location is part of the hash, an exception is registered anew when a new version of the
 * application moves the line of a frame on its stack trace.
 *
 * <p>Which frames are own code is decided here as well: the filtered stack trace served to the UI
 * comes from {@link #findOwnCodeFrames}.
 */
public interface ExceptionHashCalculator {

  /**
   * Calculates the hash of the given exceptions chain.
   *
   * @param exceptionsChain exceptions chain, may be {@code null} or empty, in which case the hash
   *     of the empty source is returned; callers decide whether an event without exceptions is
   *     persisted at all
   * @return lowercase SHA-256 hex of the normalized exceptions chain
   */
  String calculateExceptionHash(ExceptionDescription[] exceptionsChain);

  /**
   * Finds the frames of the exception's stack trace which belong to the own code packages, for the
   * filtered stack trace the UI shows, see {@link TraceEventsEnricher}. Generated classes of the
   * own code, such as proxies and lambdas, do not count as own code.
   *
   * @param exception the exception; {@code null} or without a stack trace means no own code frames
   * @param ownCodePackages base packages of the own code, as returned by {@link
   *     OwnCodePackages#getBasePackages()}; {@code null} or empty means no own code frames
   * @return the frames in stack trace order; empty when the exception has none
   */
  List<StackTraceRow> findOwnCodeFrames(
      ExceptionDescription exception, List<String> ownCodePackages);
}
