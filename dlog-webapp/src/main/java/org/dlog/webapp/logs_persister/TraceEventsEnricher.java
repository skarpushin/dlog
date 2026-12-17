package org.dlog.webapp.logs_persister;

/**
 * Enriches a stored trace event with the filtered stack trace of every exception it carries, so
 * that the UI renders a trace without any logic of its own: which frames are own code is decided in
 * one place only, the {@link ExceptionHashCalculator} - the same that calculates exception hashes.
 *
 * <p>Events without exceptions are served exactly as stored. An event with exceptions is served
 * with its exceptions as {@link TraceEventException}s: carrying the filtered stack trace where the
 * filter applies and none anywhere else.
 */
public interface TraceEventsEnricher {

  /**
   * @param storedEventJson one stored event, exactly as persisted
   * @return the event with each exception served as a {@link TraceEventException}; {@code
   *     storedEventJson} itself when the event has no exceptions or the stored line could not be
   *     read
   */
  String enrich(String storedEventJson);
}
