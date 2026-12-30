package org.dlog.webapp.live_updates;

import org.dlog.webapp.db.rows.SpanRow;

/**
 * Carries one span of a trace to a trace page which watches for it: the header of the span, which
 * the page shows in its tree of spans, and whether the page shows the events of the span.
 */
public class TraceLiveSpanDto {

  /** Holds the span row, the way the spans endpoint of the trace serves it. */
  private SpanRow span;

  /**
   * Tells whether the page shows the events of the span. A page about a whole trace shows the
   * events of every span; a page about one span shows the events of that span and, when it includes
   * the spans nested in it, of every span nested in it.
   */
  private boolean selected;

  public SpanRow getSpan() {
    return span;
  }

  public void setSpan(SpanRow span) {
    this.span = span;
  }

  public boolean isSelected() {
    return selected;
  }

  public void setSelected(boolean selected) {
    this.selected = selected;
  }
}
