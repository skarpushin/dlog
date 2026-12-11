package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class HumanReadableDurationTest {

  @Test
  void formatsTheTwoMostSignificantUnits() {
    assertEquals("<1 s", HumanReadableDuration.format(0));
    assertEquals("<1 s", HumanReadableDuration.format(999));
    assertEquals("42 s", HumanReadableDuration.format(42_000));
    assertEquals("5 min 30 s", HumanReadableDuration.format(5 * 60_000L + 30_000L));
    assertEquals("5 min", HumanReadableDuration.format(5 * 60_000L));
    assertEquals("2 h 5 min", HumanReadableDuration.format(2 * 3_600_000L + 5 * 60_000L));
    assertEquals("2 h", HumanReadableDuration.format(2 * 3_600_000L));
    assertEquals("3 d 4 h", HumanReadableDuration.format(3 * 86_400_000L + 4 * 3_600_000L));
    assertEquals("3 d", HumanReadableDuration.format(3 * 86_400_000L));
  }
}
