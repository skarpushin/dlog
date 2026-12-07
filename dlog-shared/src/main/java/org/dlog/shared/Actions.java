package org.dlog.shared;

/**
 * Shared constants around span/event action strings. Used both by the client (when building
 * actions) and by the server (when interpreting them), so the contract stays in one place.
 */
public final class Actions {

  /**
   * Prefix of the action assigned by the client to events which had no TraceId (last resort
   * fallback, see LogEventDataMapperNoTraceIdFixImpl). The server persists such spans with the
   * {@code noTraceId} marker so they can be filtered out of the traces list.
   */
  public static final String NO_TRACE_ID_PREFIX = "no TraceID:";

  private Actions() {}
}
