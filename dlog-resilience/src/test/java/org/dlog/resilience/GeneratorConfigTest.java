package org.dlog.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GeneratorConfigTest {

  @Test
  void defaultsAreSensible() {
    GeneratorConfig config = new GeneratorConfig();
    assertEquals("localhost", config.getHost());
    assertEquals(4223, config.getPort());
    assertEquals("client", config.getUser());
    assertEquals("123", config.getPassword());
    assertEquals(4, config.getThreads());
    assertEquals(1.0, config.getDurationHours());
    assertEquals(0, config.getTraces());
    assertEquals(20000, config.getMaxEvents());
    assertEquals(16384, config.getMaxMessageBytes());
    assertEquals(0.3, config.getExceptionRate());
    assertEquals(4, config.getEventDelayMillis());
    assertEquals(30, config.getConnectTimeoutSeconds());
    assertEquals("./dlog-resilience-reference.jsonl", config.getOutput());
    assertFalse(config.isSeedExplicit());
    config.validate();
  }

  @Test
  void parsesSpaceSeparatedArguments() {
    GeneratorConfig config =
        GeneratorConfig.parse(
            new String[] {
              "--host", "dlog.local",
              "--port", "5100",
              "--threads", "8",
              "--event-delay-millis", "12"
            });
    assertEquals("dlog.local", config.getHost());
    assertEquals(5100, config.getPort());
    assertEquals(8, config.getThreads());
    assertEquals(12, config.getEventDelayMillis());
  }

  @Test
  void parsesKeyValueSyntax() {
    GeneratorConfig config =
        GeneratorConfig.parse(
            new String[] {
              "--port=9999",
              "--traces=7",
              "--exception-rate=0.75",
              "--seed=42",
              "--event-delay-millis=0"
            });
    assertEquals(9999, config.getPort());
    assertEquals(7, config.getTraces());
    assertEquals(0.75, config.getExceptionRate());
    assertEquals(0, config.getEventDelayMillis());
    assertTrue(config.isSeedExplicit());
    assertEquals(42L, config.resolveSeed());
  }

  @Test
  void removedMaxPendingEventsParameterIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> GeneratorConfig.parse(new String[] {"--max-pending-events", "25000"}));
  }

  @Test
  void unknownParameterIsRejected() {
    assertThrows(
        IllegalArgumentException.class, () -> GeneratorConfig.parse(new String[] {"--nope", "1"}));
  }

  @Test
  void missingValueIsRejected() {
    assertThrows(
        IllegalArgumentException.class, () -> GeneratorConfig.parse(new String[] {"--port"}));
  }

  @Test
  void invalidNumberIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> GeneratorConfig.parse(new String[] {"--port", "abc"}));
  }

  @Test
  void validationRejectsInvalidValues() {
    GeneratorConfig zeroThreads = GeneratorConfig.parse(new String[] {"--threads", "0"});
    assertThrows(IllegalArgumentException.class, zeroThreads::validate);

    GeneratorConfig badRate = GeneratorConfig.parse(new String[] {"--exception-rate", "1.5"});
    assertThrows(IllegalArgumentException.class, badRate::validate);

    GeneratorConfig badPort = GeneratorConfig.parse(new String[] {"--port", "0"});
    assertThrows(IllegalArgumentException.class, badPort::validate);

    GeneratorConfig badEvents = GeneratorConfig.parse(new String[] {"--max-events", "-3"});
    assertThrows(IllegalArgumentException.class, badEvents::validate);

    GeneratorConfig negativeDelay =
        GeneratorConfig.parse(new String[] {"--event-delay-millis", "-1"});
    assertThrows(IllegalArgumentException.class, negativeDelay::validate);
  }

  @Test
  void usageDescribesModesAndParameters() {
    String usage = GeneratorConfig.usage();
    assertTrue(usage.contains("--threads"));
    assertTrue(usage.contains("--duration-hours"));
    assertTrue(usage.contains("--traces"));
    assertTrue(usage.contains("--max-events"));
    assertTrue(usage.contains("--max-message-bytes"));
    assertTrue(usage.contains("--exception-rate"));
    assertTrue(usage.contains("--event-delay-millis"));
    assertTrue(usage.contains("0 means full speed"));
    assertTrue(usage.contains("except --event-delay-millis"));
    assertTrue(usage.contains("--connect-timeout-seconds"));
    assertTrue(usage.contains("fail fast instead of hanging forever"));
    assertFalse(usage.contains("--max-pending-events"));
    assertTrue(usage.contains("--output"));
    assertTrue(usage.contains("--seed"));
    assertTrue(usage.contains("generate"));
    assertTrue(usage.contains("verify"));
  }
}
