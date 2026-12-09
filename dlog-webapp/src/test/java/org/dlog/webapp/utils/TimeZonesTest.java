package org.dlog.webapp.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class TimeZonesTest {

  @Test
  void resolveMustFallBackToUtc() {
    assertEquals(TimeZones.DEFAULT_ZONE, TimeZones.resolve(null), "null cookie must mean UTC");
    assertEquals(TimeZones.DEFAULT_ZONE, TimeZones.resolve(""), "empty cookie must mean UTC");
    assertEquals(TimeZones.DEFAULT_ZONE, TimeZones.resolve("   "), "blank cookie must mean UTC");
    assertEquals(
        TimeZones.DEFAULT_ZONE, TimeZones.resolve("garbage"), "invalid cookie must mean UTC");
    assertEquals(
        TimeZones.DEFAULT_ZONE, TimeZones.resolve("Not/AZone"), "unknown IANA id must mean UTC");
  }

  @Test
  void resolveMustParseValidCookie() {
    assertEquals(
        TimeZones.DEFAULT_ZONE, TimeZones.resolve("UTC"), "UTC cookie must resolve to UTC");
    assertEquals(ZoneId.of("Europe/Berlin"), TimeZones.resolve("Europe/Berlin"));
    assertEquals(
        ZoneId.of("Asia/Tokyo"),
        TimeZones.resolve("  Asia/Tokyo  "),
        "cookie value must be trimmed");
    // offset-based ids are valid ZoneIds: a manually crafted cookie with one is honored too
    assertEquals(ZoneId.of("+05:00"), TimeZones.resolve("+05:00"));
  }

  @Test
  void availableZonesMustStartWithUtcAndBeSortedWithoutDuplicates() {
    List<String> zones = TimeZones.availableZones();

    assertEquals(TimeZones.DEFAULT_ZONE.getId(), zones.get(0), "UTC must be the first option");
    assertEquals(zones.size(), new HashSet<>(zones).size(), "zone ids must not repeat");

    // on some JVMs "UTC" also appears among IANA ids: it must be listed exactly once
    assertEquals(1, zones.stream().filter(z -> z.equals("UTC")).count());

    List<String> tail = zones.subList(1, zones.size());
    assertEquals(tail.stream().sorted().toList(), tail, "IANA zone ids must be sorted");
    assertTrue(zones.contains("Europe/Berlin"), "major zones must be offered");
    assertTrue(zones.contains("Asia/Tokyo"), "major zones must be offered");
  }
}
