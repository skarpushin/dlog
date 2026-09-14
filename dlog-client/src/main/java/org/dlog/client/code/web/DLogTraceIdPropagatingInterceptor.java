package org.dlog.client.code.web;

import java.io.IOException;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.LogSpan;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

public class DLogTraceIdPropagatingInterceptor implements ClientHttpRequestInterceptor {
  private final Logger log = LoggerFactory.getLogger(getClass());

  @Override
  public ClientHttpResponse intercept(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    LogSpan currentSpan = DLogContextHolder.getIfPresent();
    if (currentSpan == null) {
      log.warn(
          "Current thread has no LogSpan initialized. Make sure to wrap all your execution into LogSpan using DLogContextHolder.newSpan(...)");
      return execution.execute(request, body);
    }

    HttpHeaders header = request.getHeaders();
    if (!header.containsKey(DLogHeaderNames.HTTP_HEADER_TRACE_ID)) {
      header.set(DLogHeaderNames.HTTP_HEADER_TRACE_ID, currentSpan.getTraceId());
    }
    if (!header.containsKey(DLogHeaderNames.HTTP_HEADER_PARENT_SPAN_ID)) {
      header.set(DLogHeaderNames.HTTP_HEADER_PARENT_SPAN_ID, currentSpan.getSpanId());
    }

    return execution.execute(request, body);
  }
}
