package org.dlog.webapp.metrics;

/** Provides size occupied by the logs index database. Implementation is dialect-specific */
public interface IndexDbSizeProvider {

  /**
   * @return size of the logs index database in bytes, negative value when it cannot be determined
   */
  long getIndexDbSizeBytes();
}
