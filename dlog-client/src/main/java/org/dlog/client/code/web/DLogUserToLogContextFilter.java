package org.dlog.client.code.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.io.IOException;
import org.dlog.client.code.DLogContextHolder;
import org.dlog.client.code.api.LogSpan;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.filter.GenericFilterBean;

public class DLogUserToLogContextFilter extends GenericFilterBean {
  public DLogUserToLogContextFilter() {}

  @Override
  public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
      throws IOException, ServletException {

    propagateUserToLogContext();

    chain.doFilter(request, response);
  }

  private void propagateUserToLogContext() {
    LogSpan span = DLogContextHolder.getIfPresent();
    if (span == null) {
      return;
    }

    try {
      SecurityContext context = SecurityContextHolder.getContext();
      if (context == null) {
        return;
      }
      Authentication authentication = context.getAuthentication();
      if (authentication == null || authentication instanceof AnonymousAuthenticationToken) {
        return;
      }

      Object principal = authentication.getPrincipal();
      if (principal == null) {
        return;
      }

      if (principal instanceof UserDetails) {
        span.setUser(((UserDetails) principal).getUsername());
      }
    } catch (Exception e) {
      // The user name on the span is auxiliary: the request goes on, the exception is only traced
      logger.debug("Failed to set the authenticated user on the current log span", e);
    }
  }
}
