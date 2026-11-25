package org.dlog.webapp.metrics;

/** Provides metrics for the metrics page. */
public interface MetricsService {
  /**
   * Collects metrics. Traces-related metrics are calculated on request, stored logs size is served
   * from a periodically refreshed cache along with the moment of time it was calculated at, events
   * rate metrics are maintained in real-time and returned immediately
   */
  MetricsData getMetrics();
}
