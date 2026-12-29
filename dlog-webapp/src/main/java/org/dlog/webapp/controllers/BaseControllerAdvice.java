package org.dlog.webapp.controllers;

import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.dlog.webapp.security.DLogRoles;
import org.dlog.webapp.utils.TimeZones;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.summerb.security.api.Roles;

/**
 * Adds to every page what it shows about the user of the request. A page offers in its menu only
 * the pages which the user may open, so that a user without a role sees no link which would be
 * refused.
 */
@ControllerAdvice
public class BaseControllerAdvice {

  /** The roles whose users may read the stored logs in the WebUI. */
  private static final Set<String> READING_ROLES =
      Set.of(Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG_READ);

  /** The roles whose users may change the configuration of the WebUI. */
  private static final Set<String> CONFIGURING_ROLES =
      Set.of(Roles.ROLE_ADMIN, DLogRoles.ROLE_DLOG_CONFIGURE);

  @ModelAttribute("currentUserName")
  public String currentUserName() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null) {
      return null;
    }
    return authentication.getName();
  }

  /** Says whether the user of the request may read the stored logs in the WebUI. */
  @ModelAttribute("canRead")
  public boolean canRead() {
    return userHasAnyRole(READING_ROLES);
  }

  /** Says whether the user of the request may configure the WebUI. */
  @ModelAttribute("canConfigure")
  public boolean canConfigure() {
    return userHasAnyRole(CONFIGURING_ROLES);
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

  private static boolean userHasAnyRole(Set<String> roles) {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication != null
        && authentication.getAuthorities().stream()
            .anyMatch(authority -> roles.contains(authority.getAuthority()));
  }
}
