package org.dlog.webapp.utils;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Resolves the user's preferred timezone for rendering timestamps in the WebUI.
 *
 * <p>The timezone is passed from the browser in the {@link #COOKIE_NAME} cookie; when the cookie is
 * absent or holds an unrecognized value, the {@link #DEFAULT_ZONE} is used. The default must be
 * selectable, so it is always included in {@link #availableZones()} even though it is not an IANA
 * zone id.
 */
public class TimeZones {
  public static final String COOKIE_NAME = "timezone";
  public static final ZoneId DEFAULT_ZONE = ZoneId.of("UTC");

  /**
   * Resolves the given cookie value to a {@link ZoneId}. {@code null}, blank and invalid values
   * resolve to {@link #DEFAULT_ZONE}.
   */
  public static ZoneId resolve(String cookieValue) {
    if (cookieValue == null || cookieValue.isBlank()) {
      return DEFAULT_ZONE;
    }
    try {
      return ZoneId.of(cookieValue.trim());
    } catch (DateTimeException e) {
      return DEFAULT_ZONE;
    }
  }

  /**
   * Returns available timezones for the selector: {@link #DEFAULT_ZONE} first, followed by all IANA
   * zone ids sorted alphabetically. Some JVMs expose {@code UTC} (and aliases like {@code GMT}) in
   * their available zone ids, so the default id is deduplicated before being pinned to the first
   * position.
   */
  public static List<String> availableZones() {
    List<String> ret = new ArrayList<>(ZoneId.getAvailableZoneIds());
    ret.remove(DEFAULT_ZONE.getId());
    ret.sort(Comparator.naturalOrder());
    ret.add(0, DEFAULT_ZONE.getId());
    return ret;
  }
}
