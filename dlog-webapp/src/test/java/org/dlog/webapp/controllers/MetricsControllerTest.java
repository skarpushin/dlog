package org.dlog.webapp.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.dlog.webapp.MenuLinks;
import org.dlog.webapp.MvcActions;
import org.dlog.webapp.metrics.MetricsDto;
import org.dlog.webapp.metrics.MetricsService;
import org.junit.jupiter.api.Test;

/** Verifies that the metrics page offers in its menu only the pages which the user may open. */
class MetricsControllerTest {

  private final MetricsService metricsService = mock(MetricsService.class);

  private final MvcActions mvc = MvcActions.renderingPages(new MetricsController(metricsService));

  @Test
  void menuOffersAUserWhoMayOnlyReadThePagesWhichReadAndNoConfigurationPage() throws Exception {
    when(metricsService.getMetrics()).thenReturn(new MetricsDto());

    String page = mvc.pageOfUser("/metrics", "DLOG_READ");

    assertEquals(200, mvc.status());
    MenuLinks.assertMenuOfReader(page);
  }
}
