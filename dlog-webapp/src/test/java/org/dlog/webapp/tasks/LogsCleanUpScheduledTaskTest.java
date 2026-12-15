package org.dlog.webapp.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.commons.io.FileUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.impl.LogLinesIoServiceFileBasedImpl;
import org.dlog.webapp.metrics.StoredLogsSizeCache;
import org.dlog.webapp.utils.StorageSize;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.summerb.easycrud.query.OrderBy;
import org.summerb.easycrud.query.Query;
import org.summerb.methodCapturers.SerializableFunction;
import org.summerb.utils.easycrud.api.dto.PagerParams;

/**
 * Verifies that the space cleanup pass ({@code eliminateExcessiveSpaceConsumption}) deletes traces
 * in batched pages: one {@code findPage} per page of the oldest traces, one query per table per
 * page, and the bytes reported by {@link LogLinesIoService#delete(String, long)} subtracted locally
 * - so there is no directory re-scan and no repeated page requests after every deleted trace. A
 * page is processed as a whole even when the threshold is crossed in the middle, and a failure to
 * delete one trace's files neither aborts the run nor affects the other traces.
 *
 * <p>Also verifies that the age pass ({@code deleteOldLogs}) deletes DB rows in batches: one query
 * per table for a whole page of traces, requested by pages of {@link
 * LogsCleanUpScheduledTask#AGE_PASS_PAGE_SIZE} traces.
 *
 * <p>And that the bytes freed by a run are reported back to the {@link StoredLogsSizeCache}
 * snapshot, so the next run sees the reduced size instead of deleting the same over-the-limit
 * amount again - which would wipe all stored logs, as happened in production.
 *
 * <p>And that the orphaned files sweep removes only aged files whose traces do not exist in the
 * database, while a whole {@link LogsCleanUpScheduledTask#cleanup()} run emits at most one log
 * record - and only when something was deleted - summarizing deleted traces, freed disk space,
 * duration and the deletion rates.
 */
class LogsCleanUpScheduledTaskTest {

  private static final long BUCKET_MILLIS = Instant.now().minus(Duration.ofDays(31)).toEpochMilli();

  @TempDir Path tempDir;

  private SpanRowService spanRowService;
  private ExceptionInstanceRowService exceptionInstanceRowService;
  private LogLinesIoService logLinesIoService;
  private StoredLogsSizeCache sizeCache;
  private Query<String, SpanRow> spanQuery;
  private Query<Long, ExceptionInstanceRow> exceptionQuery;
  // values passed to IN conditions of each deleteByQuery call, in call order
  private final List<Collection<?>> spanInValues = new ArrayList<>();
  private final List<Collection<?>> exceptionInValues = new ArrayList<>();

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    spanRowService = mock(SpanRowService.class);
    exceptionInstanceRowService = mock(ExceptionInstanceRowService.class);
    logLinesIoService = mock(LogLinesIoService.class);
    spanQuery = (Query<String, SpanRow>) mock(Query.class);
    exceptionQuery = (Query<Long, ExceptionInstanceRow>) mock(Query.class);
    // the cache computes the real size of tempDir on the spot on first access
    sizeCache = new StoredLogsSizeCache(tempDir.toString(), System::currentTimeMillis);

    when(spanRowService.query()).thenReturn(spanQuery);
    when(exceptionInstanceRowService.query()).thenReturn(exceptionQuery);
    // Fluent Query API: all condition builders return the same query mock
    doReturn(spanQuery)
        .when(spanQuery)
        .eq(any(SerializableFunction.class), ArgumentMatchers.<String>any());
    doReturn(spanQuery).when(spanQuery).isNull(any(SerializableFunction.class));
    doReturn(spanQuery)
        .when(spanQuery)
        .le(any(SerializableFunction.class), ArgumentMatchers.<Long>any());
    doReturn(exceptionQuery)
        .when(exceptionQuery)
        .eq(any(SerializableFunction.class), ArgumentMatchers.<String>any());
    doAnswer(
            inv -> {
              spanInValues.add((Collection<?>) inv.getArgument(1));
              return spanQuery;
            })
        .when(spanQuery)
        .in(any(SerializableFunction.class), ArgumentMatchers.<Collection<String>>any());
    doAnswer(
            inv -> {
              exceptionInValues.add((Collection<?>) inv.getArgument(1));
              return exceptionQuery;
            })
        .when(exceptionQuery)
        .in(any(SerializableFunction.class), ArgumentMatchers.<Collection<String>>any());
    // deleteOldLogs() runs after the space cleanup; it must see no pages to delete
    when(spanQuery.findPage(any(PagerParams.class), any(OrderBy[].class))).thenReturn(List.of());
  }

  private LogsCleanUpScheduledTask newTask(long maxSizeBytes) {
    return new LogsCleanUpScheduledTask(
        spanRowService,
        exceptionInstanceRowService,
        logLinesIoService,
        sizeCache,
        Duration.ofDays(30),
        maxSizeBytes,
        tempDir.toString());
  }

  private static SpanRow trace(String traceId) {
    SpanRow ret = new SpanRow();
    ret.setTraceId(traceId);
    ret.setBucket(BUCKET_MILLIS);
    ret.setParentSpanId(null); // root spans have no parent span
    return ret;
  }

  private Path writeTraceFile(String traceId, String fileName, int bytes) throws IOException {
    Path traceDir =
        LogLinesIoServiceFileBasedImpl.bucketDir(tempDir.toString(), traceId, BUCKET_MILLIS);
    Files.createDirectories(traceDir);
    return Files.write(traceDir.resolve(fileName), new byte[bytes]);
  }

  @Test
  void freedBytesAreSubtractedSoLoopStopsOnceBelowThreshold() throws Exception {
    Path traceFile = writeTraceFile("t1", "t1", 100);
    long fileBytes = StorageSize.allocatedBytes(traceFile);
    // The threshold is just below the file's allocated size: removing it closes the loop.
    LogsCleanUpScheduledTask task = newTask(fileBytes - 1);

    // the page is served only once: if freed bytes were not subtracted, the size pass would ask
    // for more pages and the findPage call count below would catch it
    AtomicBoolean pageServed = new AtomicBoolean();
    when(spanQuery.findPage(any(PagerParams.class), any(OrderBy[].class)))
        .thenAnswer(
            inv -> pageServed.compareAndSet(false, true) ? List.of(trace("t1")) : List.of());
    when(logLinesIoService.delete(anyString(), anyLong())).thenReturn(fileBytes);

    task.cleanup();

    verify(logLinesIoService, times(1)).delete("t1", BUCKET_MILLIS);
    // 1 page request of the size pass + 1 of the age pass
    verify(spanQuery, times(2)).findPage(any(PagerParams.class), any(OrderBy[].class));
    verify(spanQuery, never()).findFirst(any(OrderBy[].class));
    verify(spanRowService, times(1)).deleteByQuery(any());
    verify(exceptionInstanceRowService, times(1)).deleteByQuery(any());
  }

  @Test
  void freedBytesAreReportedToCacheSoTheNextRunDoesNotDeleteAgain() throws Exception {
    // Regression test of the production incident: every run started from the same 5-minutes-
    // stale cached size and deleted the same over-the-limit amount again, until the database
    // was empty and all stored logs were gone
    Path traceFile = writeTraceFile("t1", "t1", 100);
    long fileBytes = StorageSize.allocatedBytes(traceFile);
    LogsCleanUpScheduledTask task = newTask(fileBytes - 1);

    // the page is served only once for BOTH runs: the second run must not enter the size pass
    // at all, because the first run's freed bytes are reflected in the cached snapshot
    AtomicBoolean pageServed = new AtomicBoolean();
    when(spanQuery.findPage(any(PagerParams.class), any(OrderBy[].class)))
        .thenAnswer(
            inv -> pageServed.compareAndSet(false, true) ? List.of(trace("t1")) : List.of());
    when(logLinesIoService.delete(anyString(), anyLong())).thenReturn(fileBytes);

    task.cleanup();
    task.cleanup();

    // across both runs "t1" is deleted exactly once - rows once, files once
    verify(logLinesIoService, times(1)).delete("t1", BUCKET_MILLIS);
    verify(spanRowService, times(1)).deleteByQuery(any());
    verify(exceptionInstanceRowService, times(1)).deleteByQuery(any());
    // run 1: size pass page + age pass page; run 2: age pass page only (size pass is under cap)
    verify(spanQuery, times(3)).findPage(any(PagerParams.class), any(OrderBy[].class));
  }

  @Test
  void underThresholdDirectoryIsNotCleanedUp() throws Exception {
    Path smallFile = Files.write(tempDir.resolve("small"), new byte[10]);
    LogsCleanUpScheduledTask task = newTask(StorageSize.allocatedBytes(smallFile) + 1);

    task.cleanup();

    verify(spanQuery, never()).findFirst(any(OrderBy[].class));
    verify(logLinesIoService, never()).delete(anyString(), anyLong());
    verify(spanRowService, never()).deleteByQuery(any());
    verify(exceptionInstanceRowService, never()).deleteByQuery(any());
  }

  @Test
  void loopTerminatesWhenNoMoreTracesExistEvenIfNothingWasFreed() throws Exception {
    Path t1 = writeTraceFile("t1", "t1", 100);
    LogsCleanUpScheduledTask task = newTask(StorageSize.allocatedBytes(t1) - 1);

    when(spanQuery.findPage(any(PagerParams.class), any(OrderBy[].class)))
        .thenReturn(List.of(trace("t1")))
        .thenReturn(List.of());
    // no log files for that trace on disk: nothing is subtracted, usage stays over threshold
    when(logLinesIoService.delete(anyString(), anyLong())).thenReturn(0L);

    task.cleanup();

    // second findPage() returns no traces, so the run switches to the orphaned files sweep;
    // the fresh t1 file may still belong to a live trace, so the sweep must keep it
    verify(spanQuery, times(3)).findPage(any(PagerParams.class), any(OrderBy[].class));
    verify(logLinesIoService, times(1)).delete("t1", BUCKET_MILLIS);
    assertTrue(Files.exists(t1));
  }

  @Test
  void sizePassDeletesTheWholePageEvenWhenThresholdIsCrossedMidPage() throws Exception {
    // ballast file makes the cached folder size exceed the threshold
    Path ballast = Files.write(tempDir.resolve("ballast"), new byte[100]);
    long ballastBytes = StorageSize.allocatedBytes(ballast);
    LogsCleanUpScheduledTask task = newTask(ballastBytes - 1);

    when(spanQuery.findPage(any(PagerParams.class), any(OrderBy[].class)))
        .thenReturn(List.of(trace("t1"), trace("t2"), trace("t3")))
        .thenReturn(List.of());
    // The threshold is crossed after the first trace; the whole page is still processed.
    when(logLinesIoService.delete(anyString(), anyLong())).thenReturn(ballastBytes);

    task.cleanup();

    // the whole page is processed: rows and files of all its traces are gone
    assertEquals(List.of(Set.of("t1", "t2", "t3")), asSets(spanInValues));
    assertEquals(List.of(Set.of("t1", "t2", "t3")), asSets(exceptionInValues));
    verify(logLinesIoService, times(1)).delete("t1", BUCKET_MILLIS);
    verify(logLinesIoService, times(1)).delete("t2", BUCKET_MILLIS);
    verify(logLinesIoService, times(1)).delete("t3", BUCKET_MILLIS);
  }

  @Test
  void failureToDeleteOneTracesFilesDoesNotAbortTheRun() throws Exception {
    // ballast file makes the cached folder size exceed the threshold
    Path ballast = Files.write(tempDir.resolve("ballast"), new byte[1100]);
    long ballastBytes = StorageSize.allocatedBytes(ballast);
    LogsCleanUpScheduledTask task = newTask(ballastBytes - 1);

    when(spanQuery.findPage(any(PagerParams.class), any(OrderBy[].class)))
        .thenReturn(List.of(trace("t1"), trace("t2")))
        .thenReturn(List.of());
    when(logLinesIoService.delete("t1", BUCKET_MILLIS))
        .thenThrow(new RuntimeException("disk on fire"));
    when(logLinesIoService.delete("t2", BUCKET_MILLIS)).thenReturn(ballastBytes);

    task.cleanup();

    // the failed trace does not prevent the rest of the page from being processed
    verify(logLinesIoService, times(1)).delete("t1", BUCKET_MILLIS);
    verify(logLinesIoService, times(1)).delete("t2", BUCKET_MILLIS);
    // rows of the whole page were deleted before the files, in one query per table
    verify(spanRowService, times(1)).deleteByQuery(any());
    verify(exceptionInstanceRowService, times(1)).deleteByQuery(any());
    assertEquals(List.of(Set.of("t1", "t2")), asSets(spanInValues));
  }

  @Test
  void deleteOldLogsDeletesDbRowsInBatchQueries() throws Exception {
    LogsCleanUpScheduledTask task = newTask(100); // under threshold: space cleanup is a no-op

    when(spanQuery.findPage(any(PagerParams.class), any(OrderBy[].class)))
        .thenReturn(List.of(trace("t1"), trace("t2"), trace("t3")))
        .thenReturn(List.of(trace("t4"), trace("t5")))
        .thenReturn(List.of());

    task.cleanup();

    // one DELETE per table per page of traces, not per individual traceId
    verify(spanRowService, times(2)).deleteByQuery(any());
    verify(exceptionInstanceRowService, times(2)).deleteByQuery(any());
    // each DELETE carries an IN condition with exactly the trace ids of its page
    assertEquals(List.of(Set.of("t1", "t2", "t3"), Set.of("t4", "t5")), asSets(spanInValues));
    assertEquals(List.of(Set.of("t1", "t2", "t3"), Set.of("t4", "t5")), asSets(exceptionInValues));

    // pages of AGE_PASS_PAGE_SIZE traces are requested, always starting from the beginning:
    // the pages are driven by deleting the rows, not by an ever growing offset
    ArgumentCaptor<PagerParams> pages = ArgumentCaptor.forClass(PagerParams.class);
    verify(spanQuery, times(3)).findPage(pages.capture(), any(OrderBy[].class));
    assertEquals(
        List.of(
            (long) LogsCleanUpScheduledTask.AGE_PASS_PAGE_SIZE,
            (long) LogsCleanUpScheduledTask.AGE_PASS_PAGE_SIZE,
            (long) LogsCleanUpScheduledTask.AGE_PASS_PAGE_SIZE),
        pages.getAllValues().stream().map(PagerParams::getMax).toList());
    assertEquals(
        List.of(0L, 0L, 0L), pages.getAllValues().stream().map(PagerParams::getOffset).toList());

    // log files are still removed for every trace
    verify(logLinesIoService, times(1)).delete("t1", BUCKET_MILLIS);
    verify(logLinesIoService, times(1)).delete("t2", BUCKET_MILLIS);
    verify(logLinesIoService, times(1)).delete("t3", BUCKET_MILLIS);
    verify(logLinesIoService, times(1)).delete("t4", BUCKET_MILLIS);
    verify(logLinesIoService, times(1)).delete("t5", BUCKET_MILLIS);
  }

  @Test
  void orphanSweepRemovesAgedOrphansButKeepsFreshAndKnownFiles() throws Exception {
    // ballast file makes the cached folder size exceed the threshold
    Path ballast = Files.write(tempDir.resolve("ballast"), new byte[110]);
    LogsCleanUpScheduledTask task = newTask(StorageSize.allocatedBytes(ballast) - 1);

    // orphan: an aged file whose trace does not exist in the database
    Path orphan = writeTraceFile("orphan1", "orphan1", 10);
    // orphan shard file: "{traceId}_{n}" of a trace that does not exist in the database
    Path orphanShard = writeTraceFile("oldtrace", "oldtrace_2", 10);
    // legacy flat-layout orphan: it is directly under the storage root
    Path flatOrphan = Files.write(tempDir.resolve("flat-orphan"), new byte[10]);
    // fresh file: may belong to a trace whose rows are not flushed yet - must be kept
    Path fresh = writeTraceFile("fresh", "fresh", 10);
    Path flatFresh = Files.write(tempDir.resolve("flat-fresh"), new byte[10]);
    // aged file whose trace still exists in the database - must be kept
    Path known = writeTraceFile("known", "known", 10);
    Path flatKnown = Files.write(tempDir.resolve("flat-known"), new byte[10]);
    ageFile(orphan, Duration.ofDays(31));
    ageFile(orphanShard, Duration.ofDays(31));
    ageFile(known, Duration.ofDays(31));
    ageFile(flatOrphan, Duration.ofDays(31));
    ageFile(flatKnown, Duration.ofDays(31));

    when(spanQuery.findPage(any(PagerParams.class), any(OrderBy[].class))).thenReturn(List.of());
    // traceExists() probes eq(traceId, <id>) followed by findFirst(); record the probed trace id
    // so that only the "known" probe is answered with a still-existing row
    AtomicReference<String> probedTraceId = new AtomicReference<>();
    doAnswer(
            inv -> {
              String value = inv.getArgument(1);
              if (!"".equals(value)) {
                probedTraceId.set(value);
              }
              return spanQuery;
            })
        .when(spanQuery)
        .eq(any(SerializableFunction.class), ArgumentMatchers.<String>any());
    when(spanQuery.findFirst(any(OrderBy[].class)))
        .thenAnswer(
            inv ->
                Set.of("known", "flat-known").contains(probedTraceId.get())
                    ? trace(probedTraceId.get())
                    : null);
    task.cleanup();

    verify(logLinesIoService, never()).delete(anyString(), anyLong());
    assertFalse(Files.exists(orphan));
    assertFalse(Files.exists(orphanShard));
    assertFalse(Files.exists(flatOrphan));
    assertTrue(Files.exists(fresh));
    assertTrue(Files.exists(known));
    assertTrue(Files.exists(flatFresh));
    assertTrue(Files.exists(flatKnown));
    assertTrue(Files.exists(tempDir.resolve("ballast")));
  }

  /** Sets the file's mtime to the given age before now. */
  private static void ageFile(Path file, Duration age) throws IOException {
    Files.setLastModifiedTime(
        file, FileTime.fromMillis(System.currentTimeMillis() - age.toMillis()));
  }

  /** Recorded IN values, compared order-insensitively. */
  private static List<Set<?>> asSets(List<Collection<?>> values) {
    List<Set<?>> ret = new ArrayList<>();
    for (Collection<?> value : values) {
      ret.add(new HashSet<>(value));
    }
    return ret;
  }

  @Test
  void cleanupEmitsSingleLogRecordWithDeletedTracesFreedSpaceAndDuration() throws Exception {
    Path t1 = writeTraceFile("t1", "t1", 100);
    Path t2 = writeTraceFile("t2", "t2", 10);
    Path t3 = writeTraceFile("t3", "t3", 20);
    long t1Bytes = StorageSize.allocatedBytes(t1);
    long t2Bytes = StorageSize.allocatedBytes(t2);
    long t3Bytes = StorageSize.allocatedBytes(t3);
    LogsCleanUpScheduledTask task = newTask(t1Bytes - 1);

    // The size pass removes all three traces in pages until the allocated size is under the limit.
    when(spanQuery.findPage(any(PagerParams.class), any(OrderBy[].class)))
        .thenReturn(List.of(trace("t1")))
        .thenReturn(List.of(trace("t2"), trace("t3")))
        .thenReturn(List.of());
    when(logLinesIoService.delete(anyString(), anyLong())).thenReturn(t1Bytes, t2Bytes, t3Bytes);

    List<LogEvent> events = captureTaskLogEvents(task::cleanup);

    // one cleanup operation => exactly one log record
    assertEquals(1, events.size());
    LogEvent event = events.get(0);
    assertEquals(Level.INFO, event.getLevel());
    String message = event.getMessage().getFormattedMessage();
    assertTrue(message.contains("deleted 3 traces"), message);
    assertTrue(
        message.contains(FileUtils.byteCountToDisplaySize(t1Bytes + t2Bytes + t3Bytes)), message);
    assertTrue(message.matches(".*took \\d+ ms.*"), message);
    // deletion rates are reported as well
    assertTrue(message.matches(".*\\(\\d+/sec traces, \\d+/sec bytes\\).*"), message);
  }

  @Test
  void cleanupDoesNotLogWhenNothingWasDeleted() throws Exception {
    Path smallFile = Files.write(tempDir.resolve("small"), new byte[10]);
    LogsCleanUpScheduledTask task = newTask(StorageSize.allocatedBytes(smallFile) + 1);

    List<LogEvent> events = captureTaskLogEvents(task::cleanup);

    assertTrue(events.isEmpty());
  }

  /** Attaches a capturing appender to the task's logger, runs the action, detaches it back. */
  private static List<LogEvent> captureTaskLogEvents(Runnable action) {
    Logger logger = (Logger) LogManager.getLogger(LogsCleanUpScheduledTask.class);
    Level originalLevel = logger.getLevel();
    CapturingAppender appender = new CapturingAppender();
    logger.addAppender(appender);
    logger.setLevel(Level.INFO);
    try {
      action.run();
    } finally {
      logger.removeAppender(appender);
      logger.setLevel(originalLevel);
    }
    return appender.events;
  }

  /** Captures log events emitted through the log4j2 core logger the task logs into. */
  private static final class CapturingAppender extends AbstractAppender {
    private final List<LogEvent> events = new ArrayList<>();

    private CapturingAppender() {
      super("testCapturingAppender", null, null, true, Property.EMPTY_ARRAY);
      start();
    }

    @Override
    public void append(LogEvent event) {
      events.add(event.toImmutable());
    }
  }
}
