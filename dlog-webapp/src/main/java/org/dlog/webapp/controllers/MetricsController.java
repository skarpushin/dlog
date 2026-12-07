package org.dlog.webapp.controllers;

import org.dlog.webapp.config.DLogRoles;
import org.dlog.webapp.metrics.MetricsData;
import org.dlog.webapp.metrics.MetricsService;
import org.springframework.security.access.annotation.Secured;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.summerb.security.api.Roles;

/** Displays application metrics: traces, storage sizes and real-time log events rate */
@Controller
@Secured({Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG})
public class MetricsController {
  private final MetricsService metricsService;

  public MetricsController(MetricsService metricsService) {
    this.metricsService = metricsService;
  }

  @GetMapping("/metrics")
  public String metricsPage(Model model) {
    MetricsData metrics = metricsService.getMetrics();

    model.addAttribute("metrics", metrics);

    return "metrics";
  }
}
