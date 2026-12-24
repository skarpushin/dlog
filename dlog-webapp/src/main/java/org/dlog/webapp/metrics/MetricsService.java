package org.dlog.webapp.metrics;

/** Provides metrics for the metrics page. */
public interface MetricsService {
  /**
   * Collects metrics. Traces-related metrics are calculated on request. The stored logs size is
   * served from a startup-seeded running-total cache along with the moment of time it was seeded
   * at. Events rate metrics are maintained in real time and returned immediately.
   */
  MetricsDto getMetrics();
}
