package org.dlog.webapp.controllers;

import org.springframework.util.StringUtils;

public enum Timeframe {
  LAST_30_MINUTES("30m"),
  LAST_HOUR("1h"),
  TODAY("today"),
  LAST_7_DAYS("7d"),
  LAST_30_DAYS("30d");

  private final String code;

  Timeframe(String code) {
    this.code = code;
  }

  public String getCode() {
    return code;
  }

  public static Timeframe fromCode(String code) {
    if (!StringUtils.hasText(code)) return LAST_30_MINUTES;
    for (Timeframe t : values()) {
      if (t.code.equalsIgnoreCase(code)) return t;
    }
    return LAST_30_MINUTES;
  }
}
