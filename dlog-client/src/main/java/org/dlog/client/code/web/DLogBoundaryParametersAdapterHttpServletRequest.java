package org.dlog.client.code.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.dlog.client.code.api.DLogBoundaryParametersAdapter;
import org.dlog.client.code.api.LogSpan;
import org.dlog.client.code.dto.DLogInputParameters;
import org.springframework.util.StringUtils;

public class DLogBoundaryParametersAdapterHttpServletRequest
    implements DLogBoundaryParametersAdapter<HttpServletRequest, HttpServletResponse> {

  @Override
  public DLogInputParameters tryRead(HttpServletRequest source) {
    String traceId = source.getHeader(DLogHeaderNames.HTTP_HEADER_TRACE_ID);
    String parentSpanId = source.getHeader(DLogHeaderNames.HTTP_HEADER_PARENT_SPAN_ID);

    if (!StringUtils.hasText(traceId)) {
      return null;
    }

    if (!StringUtils.hasText(parentSpanId)) {
      parentSpanId = traceId;
    }

    DLogInputParameters ret = new DLogInputParameters();
    ret.setTraceId(traceId);
    ret.setParentSpanId(parentSpanId);
    return ret;
  }

  @Override
  public void set(HttpServletResponse response, LogSpan logSpan) {
    response.setHeader(DLogHeaderNames.HTTP_HEADER_TRACE_ID, logSpan.getTraceId());
    response.setHeader(DLogHeaderNames.HTTP_HEADER_SPAN_ID, logSpan.getSpanId());
  }
}
