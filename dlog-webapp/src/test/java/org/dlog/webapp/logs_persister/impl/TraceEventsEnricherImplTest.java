package org.dlog.webapp.logs_persister.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Arrays;
import java.util.List;
import org.dlog.shared.dto.ExceptionDescription;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.dto.StackTraceRow;
import org.dlog.webapp.db.dao.OwnCodePackageRowService;
import org.dlog.webapp.db.rows.OwnCodePackageRow;
import org.dlog.webapp.logs_persister.OwnCodePackages;
import org.dlog.webapp.logs_persister.TraceEventsEnricher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The trace page renders what the server computed: every exception of a served event carries its
 * own code frames, recognized the same way as for the exception hash.
 */
class TraceEventsEnricherImplTest {
  private static final String BASE_PACKAGE = "com.acme.";

  private final Gson gson = spy(new Gson());
  private final OwnCodePackageRowService rowService = mock(OwnCodePackageRowService.class);
  private OwnCodePackages ownCodePackages;
  private TraceEventsEnricher enricher;

  /**
   * Represents the served event as the UI reads it, with an exception of the chain carrying the
   * filtered stack trace next to the stored fields. It pins the contract of the events endpoint
   * independently of how the server produces it.
   */
  private static final class ServedEvent {
    String traceId;
    String message;
    long timeStamp;
    List<ServedException> exceptionsChain;
  }

  private static final class ServedException {
    String exceptionClass;
    List<StackTraceRow> stackTrace;
    List<StackTraceRow> filteredStackTrace;
  }

  @BeforeEach
  void setUp() {
    ownCodePackages =
        new OwnCodePackagesImpl(
            rowService, System::currentTimeMillis, OwnCodePackages.REFRESH_INTERVAL);
    enricher =
        new TraceEventsEnricherImpl(new ExceptionHashCalculatorImpl(), ownCodePackages, gson);
    configureOwnCodePackages(BASE_PACKAGE);
  }

  /** Makes the cached set of own code packages hold exactly the given ones. */
  private void configureOwnCodePackages(String... basePackages) {
    when(rowService.findAll())
        .thenReturn(
            Arrays.stream(basePackages)
                .map(
                    basePackage -> {
                      OwnCodePackageRow row = new OwnCodePackageRow();
                      row.setBasePackage(basePackage);
                      return row;
                    })
                .toList());
    ownCodePackages.refresh();
  }

  private ServedEvent parseServedEvent(String stored) {
    return gson.fromJson(enricher.enrich(stored), ServedEvent.class);
  }

  private static List<String> rendered(List<StackTraceRow> frames) {
    return frames == null ? null : frames.stream().map(StackTraceRow::toString).toList();
  }

  /**
   * The exception of own and other frames is served with the own ones attached - the same the hash
   * is built from - while the rest of the event is served as it was; an exception the filter does
   * not apply to is served without a filtered stack trace.
   */
  @Test
  void attachesTheOwnCodeFramesToEachExceptionTheFilterAppliesTo() {
    ExceptionDescription mixed =
        exception(
            "java.lang.RuntimeException",
            frame("lib.Boot", "boot", "Boot.java", 7),
            frame("com.acme.Foo$$SpringCGLIB$$0", "bar", "<generated>", -1),
            frame("com.acme.Foo", "bar", "Foo.java", 10),
            frame("lib.Call", "call", "Call.java", 20));
    ExceptionDescription ownFramesOnly =
        exception("java.lang.IllegalStateException", frame("com.acme.Foo", "baz", "Foo.java", 30));
    ExceptionDescription libraryOnly =
        exception("java.io.IOException", frame("lib.Io", "read", "Io.java", 40));
    LogEventData event = event(mixed, ownFramesOnly, libraryOnly);

    ServedEvent served = parseServedEvent(gson.toJson(event));

    // the event as stored
    assertEquals(event.getTraceId(), served.traceId);
    assertEquals(event.getMessage(), served.message);
    assertEquals(event.getTimeStamp(), served.timeStamp);
    assertEquals(
        List.of(
            "java.lang.RuntimeException", "java.lang.IllegalStateException", "java.io.IOException"),
        served.exceptionsChain.stream().map(e -> e.exceptionClass).toList());
    assertEquals(4, served.exceptionsChain.get(0).stackTrace.size());
    // with the own code frames where the filter applies
    assertEquals(
        List.of("com.acme.Foo.bar(Foo.java:10)"),
        rendered(served.exceptionsChain.get(0).filteredStackTrace));
    assertNull(served.exceptionsChain.get(1).filteredStackTrace);
    assertNull(served.exceptionsChain.get(2).filteredStackTrace);
    // and those are the frames the hash is built from
    assertEquals(
        new ExceptionHashCalculatorImpl()
                .calculate(event.getExceptionsChain(), List.of(BASE_PACKAGE))
                .getOwnCodeFrames()
                .get(0)
                .stream()
                .map(StackTraceRow::toString)
                .toList(),
        rendered(served.exceptionsChain.get(0).filteredStackTrace));
  }

  /** Null exceptions in the chain are served as they are. */
  @Test
  void servesNullExceptionsAsTheyAre() {
    LogEventData event = event("failed");
    event.setExceptionsChain(
        new ExceptionDescription[] {
          null,
          exception(
              "java.lang.RuntimeException",
              frame("com.acme.Foo", "bar", "Foo.java", 10),
              frame("lib.Boot", "boot", "Boot.java", 7))
        });

    ServedEvent served = parseServedEvent(gson.toJson(event));

    assertNull(served.exceptionsChain.get(0));
    assertEquals(
        List.of("com.acme.Foo.bar(Foo.java:10)"),
        rendered(served.exceptionsChain.get(1).filteredStackTrace));
  }

  /** Most events carry no exceptions: those are not even deserialized. */
  @Test
  void servesEventsWithoutExceptionsAsStored() {
    String stored = gson.toJson(event("no exceptions here"));

    assertSame(stored, enricher.enrich(stored));
    verify(gson, never()).fromJson(anyString(), any(Class.class));
  }

  /** An event with exceptions to which the filter applies is serialized to the very same line. */
  @Test
  void leavesNoFilteredStackTraceWhereTheFilterChangesNothing() {
    LogEventData ownFramesOnly =
        event(
            exception(
                "java.lang.IllegalStateException", frame("com.acme.Foo", "bar", "Foo.java", 10)));
    assertEquals(gson.toJson(ownFramesOnly), enricher.enrich(gson.toJson(ownFramesOnly)));

    // no own code packages configured at all
    configureOwnCodePackages();
    LogEventData mixed =
        event(
            exception(
                "java.lang.RuntimeException",
                frame("com.acme.Foo", "bar", "Foo.java", 10),
                frame("lib.Boot", "boot", "Boot.java", 7)));
    assertEquals(gson.toJson(mixed), enricher.enrich(gson.toJson(mixed)));
  }

  /** Only the filtered stack trace computed now is served, whatever the stored line carried. */
  @Test
  void servesOnlyTheFilteredStackTraceItComputed() {
    LogEventData event =
        event(
            exception(
                "java.lang.RuntimeException",
                frame("com.acme.Foo", "bar", "Foo.java", 10),
                frame("lib.Boot", "boot", "Boot.java", 7)));
    JsonObject storedLine = JsonParser.parseString(gson.toJson(event)).getAsJsonObject();
    JsonObject storedException =
        storedLine.getAsJsonArray("exceptionsChain").get(0).getAsJsonObject();
    storedException.add(
        "filteredStackTrace",
        JsonParser.parseString("[{\"className\":\"stale.Frame\",\"methodName\":\"x\"}]"));

    String served = enricher.enrich(storedLine.toString());

    assertFalse(served.contains("stale.Frame"));
    assertEquals(
        List.of("com.acme.Foo.bar(Foo.java:10)"),
        rendered(
            gson.fromJson(served, ServedEvent.class).exceptionsChain.get(0).filteredStackTrace));
  }

  /** A damaged stored line is served as it is, for the client to deal with. */
  @Test
  void leavesADamagedLineAsItIs() {
    String damaged =
        "{\"traceId\":\"t1\",\"message\":\"boom\",\"exceptionsChain\":[{\"exceptionClass\"";

    assertSame(damaged, enricher.enrich(damaged));
  }

  /** The filtered traces follow the own code packages configured, not those of an earlier load. */
  @Test
  void followsTheOwnCodePackagesConfiguredNow() {
    LogEventData mixed =
        event(
            exception(
                "java.lang.RuntimeException",
                frame("com.acme.Foo", "bar", "Foo.java", 10),
                frame("lib.Boot", "boot", "Boot.java", 7),
                frame("org.other.Thing", "thing", "Thing.java", 1)));
    String stored = gson.toJson(mixed);

    // none configured: nothing to filter out
    configureOwnCodePackages();
    assertFalse(enricher.enrich(stored).contains("\"filteredStackTrace\""));

    configureOwnCodePackages("org.other.");
    assertEquals(
        List.of("org.other.Thing.thing(Thing.java:1)"),
        rendered(parseServedEvent(stored).exceptionsChain.get(0).filteredStackTrace));

    configureOwnCodePackages(BASE_PACKAGE, "org.other.");
    assertEquals(
        List.of("com.acme.Foo.bar(Foo.java:10)", "org.other.Thing.thing(Thing.java:1)"),
        rendered(parseServedEvent(stored).exceptionsChain.get(0).filteredStackTrace));
  }

  private static LogEventData event(ExceptionDescription... exceptionsChain) {
    LogEventData ret = event("something happened");
    ret.setExceptionsChain(exceptionsChain);
    return ret;
  }

  private static LogEventData event(String message) {
    LogEventData ret = new LogEventData();
    ret.setTraceId("t1");
    ret.setSpanId("s1");
    ret.setTimeStamp(1_734_500_000_000L);
    ret.setMessage(message);
    ret.setServiceName("service");
    return ret;
  }

  private static ExceptionDescription exception(
      String exceptionClass, StackTraceRow... stackTrace) {
    ExceptionDescription ret = new ExceptionDescription();
    ret.setExceptionClass(exceptionClass);
    ret.setMessage("message of " + exceptionClass);
    ret.setStackTrace(stackTrace);
    return ret;
  }

  private static StackTraceRow frame(
      String className, String methodName, String fileName, int lineNumber) {
    StackTraceRow ret = new StackTraceRow();
    ret.setClassName(className);
    ret.setMethodName(methodName);
    ret.setFileName(fileName);
    ret.setLineNumber(lineNumber);
    return ret;
  }
}
