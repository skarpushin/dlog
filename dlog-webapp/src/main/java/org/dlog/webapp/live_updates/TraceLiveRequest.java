package org.dlog.webapp.live_updates;

/**
 * Describes one trace page or span page which watches for the events and spans which the trace
 * stores while it is shown, see {@link LiveUpdatesRegistry#openTraceStream}: what the page shows,
 * and how many events of the trace it holds when its stream opens.
 */
public class TraceLiveRequest {

  /** Holds the id of the trace whose events and spans the page shows. */
  private String traceId;

  /**
   * Holds the id of the span the page is about; {@code null} when the page shows the whole trace.
   */
  private String focusSpanId;

  /**
   * Tells whether a page about one span shows the events of the spans nested in it as well, the way
   * the page selects them when it loads.
   */
  private boolean recursive;

  /**
   * Holds how many events of the trace the page holds when its stream opens: the stream sends the
   * events which come after them, so that the page receives nothing twice.
   */
  private long knownEventCount;

  public String getTraceId() {
    return traceId;
  }

  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  public String getFocusSpanId() {
    return focusSpanId;
  }

  public void setFocusSpanId(String focusSpanId) {
    this.focusSpanId = focusSpanId;
  }

  public boolean isRecursive() {
    return recursive;
  }

  public void setRecursive(boolean recursive) {
    this.recursive = recursive;
  }

  public long getKnownEventCount() {
    return knownEventCount;
  }

  public void setKnownEventCount(long knownEventCount) {
    this.knownEventCount = knownEventCount;
  }
}
