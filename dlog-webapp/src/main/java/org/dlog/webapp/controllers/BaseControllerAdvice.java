package org.dlog.webapp.controllers;

import java.time.ZoneId;
import java.util.List;
import org.dlog.webapp.utils.TimeZones;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.ModelAttribute;

@ControllerAdvice
public class BaseControllerAdvice {

  @ModelAttribute("currentUserName")
  public String currentUserName() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null) {
      return null;
    }
    return authentication.getName();
  }

  /**
   * Returns the timezone used to render timestamps, which is resolved from the cookie and defaults
   * to UTC.
   */
  @ModelAttribute("tz")
  public ZoneId timezone(
      @CookieValue(name = TimeZones.COOKIE_NAME, required = false) String timezoneCookie) {
    return TimeZones.resolve(timezoneCookie);
  }

  /** Returns the zone ids to offer in the timezone selector. */
  @ModelAttribute("availableTimeZones")
  public List<String> availableTimeZones() {
    return TimeZones.availableZones();
  }
}
