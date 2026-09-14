package org.dlog.client.code.web;

import jakarta.servlet.http.HttpServletRequest;
import org.dlog.client.code.api.DLogActionDiscover;

public class DLogActionDiscoverHttpServletRequestImpl
    implements DLogActionDiscover<HttpServletRequest> {

  @Override
  public String discover(HttpServletRequest source) {
    if (source == null || source.getMethod() == null || source.getRequestURI() == null) {
      return null;
    }

    return source.getMethod() + " " + source.getRequestURI();
  }
}
