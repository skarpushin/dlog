package org.dlog.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** Verifies parsing, defaults, and validation rules of the {@code throughput} mode config. */
class ThroughputConfigTest {

  @Test
  void defaultsAreSensible() {
    ThroughputConfig config = ThroughputConfig.parse(new String[0]);
    assertEquals("localhost", config.getHost());
    assertEquals(4223, config.getPort());
    assertEquals("client", config.getUser());
    assertEquals("123", config.getPassword());
    assertEquals(4, config.getThreads());
    assertEquals(1.0, config.getDurationHours());
    assertEquals(0, config.getTraces());
    assertEquals(200, config.getMaxEvents());
    assertEquals(16384, config.getMaxMessageBytes());
    assertEquals(0.3, config.getExceptionRate());
    assertEquals("./dlog-throughput-reference.jsonl", config.getOutput());
    assertEquals(1000, config.getStartRateEps());
    assertEquals(50, config.getMinRateEps());
    assertEquals(2, config.getAdjustIntervalSeconds());
  }

  @Test
  void parsesKeyValueAndKeyEqualsValueForms() {
    ThroughputConfig config =
        ThroughputConfig.parse(
            new String[] {
              "--host",
              "example.com",
              "--port=5223",
              "--threads",
              "8",
              "--max-events=100",
              "--start-rate-eps",
              "2500.5",
              "--min-rate-eps",
              "10",
              "--adjust-interval-seconds=5",
              "--output",
              "/tmp/perf.jsonl",
            });

    assertEquals("example.com", config.getHost());
    assertEquals(5223, config.getPort());
    assertEquals(8, config.getThreads());
    assertEquals(100, config.getMaxEvents());
    assertEquals(2500.5, config.getStartRateEps());
    assertEquals(10, config.getMinRateEps());
    assertEquals(5, config.getAdjustIntervalSeconds());
    assertEquals("/tmp/perf.jsonl", config.getOutput());
  }

  @Test
  void validConfigurationPassesValidation() {
    ThroughputConfig config =
        ThroughputConfig.parse(new String[] {"--start-rate-eps", "500", "--min-rate-eps", "500"});
    config.validate();
  }

  @Test
  void startRateBelowMinRateIsRejected() {
    ThroughputConfig config =
        ThroughputConfig.parse(new String[] {"--start-rate-eps", "10", "--min-rate-eps", "50"});
    assertThrows(IllegalArgumentException.class, config::validate);
  }

  @Test
  void zeroOrNegativeRateIsRejected() {
    ThroughputConfig config = ThroughputConfig.parse(new String[] {"--start-rate-eps", "0"});
    assertThrows(IllegalArgumentException.class, config::validate);
  }

  @Test
  void zeroAdjustIntervalIsRejected() {
    ThroughputConfig config =
        ThroughputConfig.parse(new String[] {"--adjust-interval-seconds", "0"});
    assertThrows(IllegalArgumentException.class, config::validate);
  }

  @Test
  void unknownParameterIsRejected() {
    assertThrows(
        IllegalArgumentException.class, () -> ThroughputConfig.parse(new String[] {"--bogus"}));
  }

  @Test
  void nonNumericNumberIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> ThroughputConfig.parse(new String[] {"--start-rate-eps", "abc"}));
  }
}
