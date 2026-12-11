package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class IndexPreferencesTest {

  @Test
  void missingOrUnparsableCookieResolvesToDefaults() {
    assertEquals(IndexPreferences.DEFAULT_PAGE_SIZE, IndexPreferences.resolvePageSize(null));
    assertEquals(IndexPreferences.DEFAULT_PAGE_SIZE, IndexPreferences.resolvePageSize("  "));
    assertEquals(IndexPreferences.DEFAULT_PAGE_SIZE, IndexPreferences.resolvePageSize("garbage"));
    assertEquals(IndexPreferences.DEFAULT_SCAN_LIMIT, IndexPreferences.resolveScanLimit(null));
    assertEquals(IndexPreferences.DEFAULT_SCAN_LIMIT, IndexPreferences.resolveScanLimit("garbage"));
  }

  @Test
  void validCookieValuesAreHonored() {
    assertEquals(50, IndexPreferences.resolvePageSize("50"));
    assertEquals(1000, IndexPreferences.resolvePageSize("1000"));
    assertEquals(100, IndexPreferences.resolveScanLimit("100"));
    assertEquals(20000, IndexPreferences.resolveScanLimit("20000"));
  }

  @Test
  void outOfRangeCookieValuesAreClamped() {
    assertEquals(1, IndexPreferences.resolvePageSize("0"));
    assertEquals(IndexPreferences.MAX_PAGE_SIZE, IndexPreferences.resolvePageSize("99999"));
    assertEquals(1, IndexPreferences.resolveScanLimit("0"));
    assertEquals(IndexPreferences.MAX_SCAN_LIMIT, IndexPreferences.resolveScanLimit("30000"));
  }
}
