package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class HumanReadableSizeTest {

  @Test
  void plainNumberIsAByteCount() {
    assertEquals(1536L, HumanReadableSize.humanReadableSizeToByteCount("1536"));
  }

  @Test
  void numberWithUnitIsMultipliedByTheUnitFactor() {
    assertEquals(1024L, HumanReadableSize.humanReadableSizeToByteCount("1 KB"));
    assertEquals(5L * 1024 * 1024, HumanReadableSize.humanReadableSizeToByteCount("5 MB"));
    assertEquals(10L * 1024 * 1024 * 1024, HumanReadableSize.humanReadableSizeToByteCount("10 GB"));
  }

  @Test
  void unsupportedUnitIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> HumanReadableSize.humanReadableSizeToByteCount("1 TB"));
  }
}
