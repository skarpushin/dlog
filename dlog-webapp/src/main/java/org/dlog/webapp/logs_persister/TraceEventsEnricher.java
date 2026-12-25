package org.dlog.webapp.logs_persister;

/**
 * Enriches a stored trace event with the title and the stack trace of every exception it carries,
 * formatted the way Java prints a stack trace and filtered down to the own code frames where the
 * filter applies, so that the UI renders a trace without any logic of its own. Which frames are own
 * code is decided in one place only, the {@link ExceptionHashCalculator}, which also calculates
 * exception hashes.
 *
 * <p>Events without exceptions are served exactly as stored. An event with exceptions is served
 * with its exceptions as {@link TraceEventExceptionDto}s, which carry the filtered stack trace
 * where the filter applies and none anywhere else.
 */
public interface TraceEventsEnricher {

  /**
   * Enriches the given stored event JSON with the title and the stack traces of its exceptions.
   *
   * @param storedEventJson one stored event, exactly as persisted
   * @return the event with each exception served as a {@link TraceEventExceptionDto}; {@code
   *     storedEventJson} itself when the event has no exceptions or the stored line could not be
   *     read
   */
  String enrich(String storedEventJson);
}
