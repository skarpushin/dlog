package org.dlog.webapp.logs_persister;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.db.rows.OwnCodePackageRow;
import org.dlog.webapp.logs_persister.impl.OwnCodePackagesImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Runs without any database: the row service is mocked and time is controlled, so the tests pin
 * when the set of own code packages is read from DB and what happens when that read fails. The hash
 * calculation depends on this set, so a transiently wrong set would register exceptions under wrong
 * hashes.
 */
class OwnCodePackagesTest {

  private static final Duration INTERVAL = Duration.ofMinutes(1);

  private final OwnCodePackageRowService rowService = mock(OwnCodePackageRowService.class);
  private final AtomicLong now = new AtomicLong(1_000_000L);
  private final OwnCodePackages ownCodePackages =
      new OwnCodePackagesImpl(rowService, now::get, INTERVAL);

  @Test
  void loadsOnceAndServesTheCachedSetUntilTheIntervalElapses() {
    when(rowService.findAll()).thenReturn(List.of(row(1L, "com.acme."), row(2L, "com.example.")));

    assertEquals(List.of("com.acme.", "com.example."), ownCodePackages.getBasePackages());

    now.addAndGet(INTERVAL.toMillis() - 1);
    ownCodePackages.getBasePackages();
    verify(rowService, times(1)).findAll();

    // Other nodes change the set in DB: it is picked up when the interval elapses
    when(rowService.findAll()).thenReturn(List.of(row(3L, "com.other.")));
    now.addAndGet(1);
    assertEquals(List.of("com.other."), ownCodePackages.getBasePackages());
    verify(rowService, times(2)).findAll();
  }

  @Test
  void refreshReReadsTheSetRightAway() {
    when(rowService.findAll()).thenReturn(List.of(row(1L, "com.acme.")));
    ownCodePackages.getBasePackages();

    when(rowService.findAll()).thenReturn(List.of());
    assertEquals(List.of("com.acme."), ownCodePackages.getBasePackages(), "still cached");

    ownCodePackages.refresh();
    assertEquals(List.of(), ownCodePackages.getBasePackages());
    verify(rowService, times(2)).findAll();
  }

  @Test
  void failedRefreshKeepsThePreviouslyLoadedSetAndRetriesAfterTheInterval() {
    when(rowService.findAll())
        .thenReturn(List.of(row(1L, "com.acme.")))
        .thenThrow(new IllegalStateException("db down"))
        .thenReturn(List.of(row(2L, "com.example.")));
    ownCodePackages.getBasePackages();

    now.addAndGet(INTERVAL.toMillis());
    assertEquals(
        List.of("com.acme."), ownCodePackages.getBasePackages(), "the previous set must be kept");

    // A failing DB must not add a query to every persisted exception: no retry within the interval
    now.addAndGet(INTERVAL.toMillis() - 1);
    ownCodePackages.getBasePackages();
    verify(rowService, times(2)).findAll();

    now.addAndGet(1);
    assertEquals(List.of("com.example."), ownCodePackages.getBasePackages());
  }

  @Test
  void failedFirstLoadReportsNoPackages() {
    when(rowService.findAll()).thenThrow(new IllegalStateException("db down"));

    assertEquals(List.of(), ownCodePackages.getBasePackages());
    now.addAndGet(INTERVAL.toMillis());
    assertEquals(List.of(), ownCodePackages.getBasePackages());
  }

  @Test
  void replaceRemovesAbsentPackagesAddsNewOnesKeepsExistingAndReloads() {
    when(rowService.findAll())
        .thenReturn(
            List.of(row(1L, "com.acme."), row(2L, "com.old."), row(3L, "com.keep.")),
            List.of(row(1L, "com.acme."), row(3L, "com.keep."), row(4L, "com.new.")));

    ownCodePackages.replace(List.of("com.new.", "com.keep.", "com.acme."));

    verify(rowService).deleteById(2L);
    verify(rowService, never()).deleteById(1L);
    verify(rowService, never()).deleteById(3L);
    verify(rowService).create(argThat(OwnCodePackagesTest::isNewPackage));
    verify(rowService, times(1)).create(any());
    assertEquals(List.of("com.acme.", "com.keep.", "com.new."), ownCodePackages.getBasePackages());
    verify(rowService, times(2)).findAll();
  }

  private static boolean isNewPackage(OwnCodePackageRow row) {
    return "com.new.".equals(row.getBasePackage());
  }

  @Test
  void replaceWithEmptySetRemovesEverything() {
    when(rowService.findAll()).thenReturn(List.of(row(1L, "com.acme.")), List.of());

    ownCodePackages.replace(List.of());

    verify(rowService).deleteById(1L);
    assertEquals(List.of(), ownCodePackages.getBasePackages());
  }

  @Test
  void noneIsNotBackedByStorageAndAlwaysReportsNoPackages() {
    OwnCodePackages notBacked = OwnCodePackages.none();

    assertEquals(List.of(), notBacked.getBasePackages());
    notBacked.refresh();
    assertEquals(List.of(), notBacked.getBasePackages());
    assertThrows(IllegalStateException.class, () -> notBacked.replace(List.of("com.acme.")));
  }

  @Test
  void parseBasePackages_normalizesDeduplicatesAndKeepsTheOrderOfEntry() {
    assertEquals(
        List.of("com.acme.", "org.example."),
        BasePackages.parse(" com.acme \n\norg.example.\ncom.acme.\n\t\ncom.acme"));
    assertEquals(List.of(), BasePackages.parse(null));
    assertEquals(List.of(), BasePackages.parse("  \n \n"));
  }

  @ParameterizedTest
  @MethodSource("enteredPackages")
  void normalizeTrimsTheEntryAndTerminatesItWithOneDot(String entered, String expected) {
    assertEquals(expected, BasePackages.normalize(entered));
  }

  static Stream<Arguments> enteredPackages() {
    return Stream.of(
        Arguments.of(" com.acme ", "com.acme."),
        Arguments.of("com.acme.", "com.acme."),
        // Whether an entry is a valid package is for the row validation to decide
        Arguments.of("com..x", "com..x."),
        Arguments.of(".", "."));
  }

  private static OwnCodePackageRow row(long id, String basePackage) {
    OwnCodePackageRow ret = new OwnCodePackageRow();
    ret.setId(id);
    ret.setBasePackage(basePackage);
    return ret;
  }
}
