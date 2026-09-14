package org.dlog.client.code.web;

import com.google.common.base.Preconditions;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.DLogActionDiscover;
import org.dlog.client.code.api.DLogBoundaryParametersAdapter;
import org.dlog.client.code.api.DLogContextFactory;
import org.dlog.client.code.api.DLogIpDiscover;
import org.dlog.client.code.api.LogSpan;
import org.dlog.client.code.dto.DLogContext;
import org.dlog.client.code.dto.DLogInputParameters;
import org.springframework.web.filter.GenericFilterBean;

public class DLogServletFilter extends GenericFilterBean {
  private final DLogBoundaryParametersAdapter<HttpServletRequest, HttpServletResponse>
      dlogBoundaryParametersAdapter;
  private final DLogContextFactory dLogContextFactory;
  private final DLogActionDiscover<HttpServletRequest> dLogActionDiscover;
  private final DLogIpDiscover<HttpServletRequest> dLogIpDiscover;

  public DLogServletFilter(
      DLogBoundaryParametersAdapter<HttpServletRequest, HttpServletResponse>
          dLogBoundaryParametersAdapter,
      DLogContextFactory dLogContextFactory,
      DLogActionDiscover<HttpServletRequest> dLogActionDiscover,
      DLogIpDiscover<HttpServletRequest> dLogIpDiscover) {
    Preconditions.checkNotNull(dLogContextFactory, "dLogContextFactory required");
    Preconditions.checkNotNull(
        dLogBoundaryParametersAdapter, "dLogBoundaryParametersAdapter required");
    Preconditions.checkNotNull(dLogActionDiscover, "dLogActionDiscover required");
    Preconditions.checkNotNull(dLogIpDiscover, "dLogIpDiscover required");
    this.dLogIpDiscover = dLogIpDiscover;
    this.dlogBoundaryParametersAdapter = dLogBoundaryParametersAdapter;
    this.dLogContextFactory = dLogContextFactory;
    this.dLogActionDiscover = dLogActionDiscover;
  }

  @Override
  public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException {
    if (!(request instanceof HttpServletRequest)) {
      chain.doFilter(request, response);
      return;
    }

    if (DLogContextHolder.getIfPresent() != null) {
      chain.doFilter(request, response);
      return;
    }

    HttpServletRequest req = (HttpServletRequest) request;
    HttpServletResponse res = (HttpServletResponse) response;
    DLogInputParameters dLogInputParameters = dlogBoundaryParametersAdapter.tryRead(req);
    DLogContext context;
    if (dLogInputParameters == null) {
      context = dLogContextFactory.createRoot();
    } else {
      context = dLogContextFactory.createNested(dLogInputParameters);
    }

    try (LogSpan logSpan = DLogContextHolder.spanFromContext(context)) {
      logSpan.setAction(dLogActionDiscover.discover(req));
      logSpan.setIP(dLogIpDiscover.discover(req));
      dlogBoundaryParametersAdapter.set(res, logSpan);
      chain.doFilter(request, response);
    }
  }
}
