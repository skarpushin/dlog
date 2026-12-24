package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class TimestampFormatTest {

  @Test
  void formatsTheMomentDownToMillisecondsInTheGivenZone() {
    long millis = Instant.parse("2026-12-23T13:05:07.123Z").toEpochMilli();

    assertEquals("2026-12-23 13:05:07.123", TimestampFormat.format(millis, ZoneOffset.UTC));
    assertEquals(
        "2026-12-23 14:05:07.123", TimestampFormat.format(millis, ZoneId.of("Europe/Berlin")));
  }
}
