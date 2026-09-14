package org.dlog.client.code.web;

import jakarta.servlet.http.HttpServletRequest;
import org.dlog.client.code.api.DLogIpDiscover;
import org.springframework.util.StringUtils;

public class DLogIpDiscoverHttpServletRequest implements DLogIpDiscover<HttpServletRequest> {
  @Override
  public String discover(HttpServletRequest req) {
    String realIp = req.getHeader("X-Real-IP");
    if (StringUtils.hasText(realIp)) {
      return realIp;
    }

    return req.getRemoteAddr();
  }
}
