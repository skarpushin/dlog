package org.dlog.webapp.controllers;

import java.time.ZoneId;
import java.util.List;
import org.summerb.utils.easycrud.api.dto.PagerParams;

public class SpansResponseDto {
  private ZoneId timezone;
  private PagerParams pagerParams;
  private long totalResults;
  private List<SpanDto> items;

  public List<SpanDto> getItems() {
    return items;
  }

  public void setItems(List<SpanDto> items) {
    this.items = items;
  }

  public ZoneId getTimezone() {
    return timezone;
  }

  public void setTimezone(ZoneId timezone) {
    this.timezone = timezone;
  }

  public long getTotalResults() {
    return totalResults;
  }

  public void setTotalResults(long totalResults) {
    this.totalResults = totalResults;
  }

  public PagerParams getPagerParams() {
    return pagerParams;
  }

  public void setPagerParams(PagerParams pagerParams) {
    this.pagerParams = pagerParams;
  }
}
