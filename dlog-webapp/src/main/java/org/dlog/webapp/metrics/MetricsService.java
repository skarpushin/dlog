package org.dlog.webapp.metrics;

/** Provides metrics for the metrics page. */
public interface MetricsService {
  /**
   * Collects metrics. Traces-related and storage size metrics are calculated on request, events
   * rate metrics are maintained in real-time and returned immediately
   */
  MetricsData getMetrics();
}
