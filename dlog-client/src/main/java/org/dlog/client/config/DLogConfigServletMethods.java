package org.dlog.client.config;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.DLogActionDiscover;
import org.dlog.client.code.api.DLogBoundaryParametersAdapter;
import org.dlog.client.code.api.DLogIpDiscover;
import org.dlog.client.code.web.DLogActionDiscoverHttpServletRequestImpl;
import org.dlog.client.code.web.DLogBoundaryParametersAdapterHttpServletRequest;
import org.dlog.client.code.web.DLogIpDiscoverHttpServletRequest;
import org.dlog.client.code.web.DLogServletFilter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;

public final class DLogConfigServletMethods {
  private DLogConfigServletMethods() {}

  public static FilterRegistrationBean<DLogServletFilter> servletFilter() {
    DLogBoundaryParametersAdapter<HttpServletRequest, HttpServletResponse>
        dLogBoundaryParametersAdapter = new DLogBoundaryParametersAdapterHttpServletRequest();
    DLogActionDiscover<HttpServletRequest> dLogActionDiscover =
        new DLogActionDiscoverHttpServletRequestImpl();
    DLogIpDiscover<HttpServletRequest> dLogIpDiscover = new DLogIpDiscoverHttpServletRequest();

    FilterRegistrationBean<DLogServletFilter> ret = new FilterRegistrationBean<>();
    ret.setOrder(Ordered.HIGHEST_PRECEDENCE);
    ret.setUrlPatterns(List.of("/*"));
    ret.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ERROR);
    ret.setFilter(
        new DLogServletFilter(
            dLogBoundaryParametersAdapter,
            DLogContextHolder.getStrategy().getdLogContextFactory(),
            dLogActionDiscover,
            dLogIpDiscover));
    return ret;
  }
}
