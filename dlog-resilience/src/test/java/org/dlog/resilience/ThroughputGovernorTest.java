package org.dlog.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Verifies the rate governor's decision logic: probing, backoff, saturation signals, and both
 * ceiling detection rules.
 */
class ThroughputGovernorTest {
  private static final long PENDING_HALF_THRESHOLD = 10_000;

  private static ThroughputGovernor newGovernor(double startRateEps, double minRateEps) {
    return new ThroughputGovernor(startRateEps, minRateEps, PENDING_HALF_THRESHOLD);
  }

  @Test
  void cleanWindowsProbeUpwardAndTrackPeak() {
    ThroughputGovernor governor = newGovernor(1000, 50);
    governor.onWindow(1000, 0, 0, 0, 0);
    assertEquals(1250, governor.getTargetRateEps());
    assertEquals(1000, governor.getPeakSustainedRateEps());
    governor.onWindow(1250, 0, 0, 0, 0);
    assertEquals(1562.5, governor.getTargetRateEps());
    assertEquals(1250, governor.getPeakSustainedRateEps());
    assertFalse(governor.isCeilingFound());
  }

  @Test
  void backoffFloorsAtMinRate() {
    ThroughputGovernor governor = newGovernor(100, 50);
    governor.onWindow(0, 1, 0, 0, 0);
    assertEquals(50, governor.getTargetRateEps());
    governor.onWindow(0, 1, 0, 0, 0);
    assertEquals(50, governor.getTargetRateEps());
    assertFalse(governor.isCeilingFound());
  }

  @Test
  void everySaturationSignalTriggersBackoff() {
    ThroughputGovernor discards = newGovernor(200, 50);
    discards.onWindow(0, 1, 0, 0, 0);
    assertEquals(100, discards.getTargetRateEps());

    ThroughputGovernor pendingAboveThreshold = newGovernor(200, 50);
    pendingAboveThreshold.onWindow(0, 0, PENDING_HALF_THRESHOLD + 1, 0, 0);
    assertEquals(100, pendingAboveThreshold.getTargetRateEps());

    ThroughputGovernor pendingAtThreshold = newGovernor(200, 50);
    pendingAtThreshold.onWindow(0, 0, PENDING_HALF_THRESHOLD, 0, 0);
    assertEquals(250, pendingAtThreshold.getTargetRateEps());

    ThroughputGovernor outstandingWrites = newGovernor(200, 50);
    outstandingWrites.onWindow(0, 0, 0, ThroughputGovernor.SATURATING_OUTSTANDING_WRITES, 0);
    assertEquals(100, outstandingWrites.getTargetRateEps());

    ThroughputGovernor outstandingWritesBelowLimit = newGovernor(200, 50);
    outstandingWritesBelowLimit.onWindow(
        0, 0, 0, ThroughputGovernor.SATURATING_OUTSTANDING_WRITES - 1, 0);
    assertEquals(250, outstandingWritesBelowLimit.getTargetRateEps());

    ThroughputGovernor writeFailures = newGovernor(200, 50);
    writeFailures.onWindow(0, 0, 0, 0, 2);
    assertEquals(100, writeFailures.getTargetRateEps());
  }

  @Test
  void firstSaturationAloneDoesNotStop() {
    ThroughputGovernor governor = newGovernor(1000, 50);
    governor.onWindow(1000, 0, 0, 0, 0);
    governor.onWindow(1250, 0, 0, 0, 0);
    governor.onWindow(1300, 5, 0, 0, 0);
    assertEquals(781.25, governor.getTargetRateEps());
    assertFalse(governor.isCeilingFound());
    assertNull(governor.getCeilingReason());
    assertEquals(1250, governor.getPeakSustainedRateEps());
  }

  @Test
  void secondUnchangedPeakSaturationStops() {
    ThroughputGovernor governor = newGovernor(1000, 50);
    governor.onWindow(1000, 0, 0, 0, 0);
    governor.onWindow(1250, 0, 0, 0, 0);
    governor.onWindow(0, 5, 0, 0, 0);
    // Probe back up without ever improving on the recorded 1250 eps peak.
    governor.onWindow(781, 0, 0, 0, 0);
    governor.onWindow(900, 0, 0, 0, 0);
    governor.onWindow(1000, 0, 0, 0, 0);
    governor.onWindow(1100, 0, 0, 0, 0);
    assertFalse(governor.isCeilingFound());
    governor.onWindow(0, 3, 0, 0, 0);
    assertTrue(governor.isCeilingFound());
    assertNotNull(governor.getCeilingReason());
    // The governor freezes once the ceiling is declared.
    double frozenRate = governor.getTargetRateEps();
    governor.onWindow(0, 0, 0, 0, 0);
    assertEquals(frozenRate, governor.getTargetRateEps());
  }

  @Test
  void improvedPeakKeepsProbingUntilTheNewCeiling() {
    ThroughputGovernor governor = newGovernor(1000, 50);
    governor.onWindow(1000, 0, 0, 0, 0);
    governor.onWindow(1200, 0, 0, 0, 0);
    governor.onWindow(0, 1, 0, 0, 0);
    // Second cycle improves the peak well beyond the 5% tolerance: 1600 > 1200 * 1.05.
    governor.onWindow(800, 0, 0, 0, 0);
    governor.onWindow(1600, 0, 0, 0, 0);
    governor.onWindow(0, 1, 0, 0, 0);
    assertFalse(governor.isCeilingFound());
    // Third cycle reproduces the 1600 eps peak within tolerance: the new ceiling is found.
    governor.onWindow(700, 0, 0, 0, 0);
    governor.onWindow(1650, 0, 0, 0, 0);
    governor.onWindow(0, 1, 0, 0, 0);
    assertTrue(governor.isCeilingFound());
  }

  @Test
  void minRateFloorRuleStopsAfterThreeSaturatedWindows() {
    ThroughputGovernor governor = newGovernor(100, 50);
    governor.onWindow(0, 1, 0, 0, 0);
    assertFalse(governor.isCeilingFound());
    governor.onWindow(0, 0, PENDING_HALF_THRESHOLD + 1, 0, 0);
    assertFalse(governor.isCeilingFound());
    governor.onWindow(0, 0, 0, ThroughputGovernor.SATURATING_OUTSTANDING_WRITES, 0);
    assertTrue(governor.isCeilingFound());
    assertNotNull(governor.getCeilingReason());
  }

  @Test
  void cleanWindowResetsTheMinRateFloorCounter() {
    ThroughputGovernor governor = newGovernor(100, 50);
    governor.onWindow(0, 1, 0, 0, 0);
    governor.onWindow(0, 1, 0, 0, 0);
    governor.onWindow(0, 0, 0, 0, 0);
    governor.onWindow(0, 1, 0, 0, 0);
    governor.onWindow(0, 1, 0, 0, 0);
    assertFalse(governor.isCeilingFound());
    governor.onWindow(0, 1, 0, 0, 0);
    assertTrue(governor.isCeilingFound());
  }

  @Test
  void writeFailureOnlySaturationNeverConfirmsCeiling() {
    ThroughputGovernor governor = newGovernor(1000, 50);
    for (int i = 0; i < 10; i++) {
      governor.onWindow(0, 0, 0, 0, 1);
    }
    assertFalse(governor.isCeilingFound());
    assertEquals(50, governor.getTargetRateEps());
  }
}
