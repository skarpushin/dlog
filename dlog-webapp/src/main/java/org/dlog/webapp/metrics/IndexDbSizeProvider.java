package org.dlog.webapp.metrics;

/**
 * Provides the size occupied by the logs index database. The implementation is dialect-specific.
 */
public interface IndexDbSizeProvider {

  /**
   * Returns the size of the logs index database in bytes, or a negative value when it cannot be
   * determined. A failing query is one such case: the implementation logs it and answers a negative
   * value, so that the metrics page still shows the rest of the metrics.
   */
  long getIndexDbSizeBytes();
}
