package org.dlog.webapp.live_updates.impl;

import com.google.common.base.Preconditions;
import com.google.gson.Gson;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import org.dlog.webapp.db.SpanRowService;
import org.dlog.webapp.db.dao.ExceptionInstanceRowService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.live_updates.IndexLiveRequest;
import org.dlog.webapp.live_updates.LiveUpdatesRegistry;
import org.dlog.webapp.live_updates.TraceLiveRequest;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.PersistedEvent;
import org.dlog.webapp.logs_persister.TraceEventsEnricher;
import org.dlog.webapp.traces_index.IndexFragmentsRenderer;
import org.dlog.webapp.traces_index.TracesIndexService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Keeps one watch per page which switched its live updates on, see {@link LiveUpdatesRegistry}. A
 * watch is registered the moment its stream opens, so that nothing the persister stores from then
 * on escapes the page, and it is forgotten when the stream ends, which happens when the page goes
 * away and when the page missed an update and has to be brought up to date by a new stream.
 *
 * <p>The persister reports on its own thread, while it holds the lock of its shard, so the registry
 * only hands the report over to the watches there. A watch sends its updates on a thread of the
 * executor, and it tells the registry through {@code WatchRegistry} when its stream ended.
 */
public class LiveUpdatesRegistryImpl implements LiveUpdatesRegistry, WatchRegistry {

  /** Holds the shortest time between two updates which one page receives. */
  public static final long BATCH_INTERVAL_MILLIS = 500;

  /** Holds how many changes a page collects at most between two of its updates. */
  public static final int MAX_PENDING_CHANGES = 10_000;

  private static final Logger log = LoggerFactory.getLogger(LiveUpdatesRegistryImpl.class);

  private final TracesIndexService tracesIndexService;
  private final IndexFragmentsRenderer fragmentsRenderer;
  private final SpanRowService spanRowService;
  private final ExceptionInstanceRowService exceptionInstanceRowService;
  private final LogLinesIoService logLinesIoService;
  private final TraceEventsEnricher traceEventsEnricher;
  private final Gson gson;
  private final ScheduledExecutorService updatesExecutor;
  private final List<PageWatch> watches = new CopyOnWriteArrayList<>();

  public LiveUpdatesRegistryImpl(
      TracesIndexService tracesIndexService,
      IndexFragmentsRenderer fragmentsRenderer,
      SpanRowService spanRowService,
      ExceptionInstanceRowService exceptionInstanceRowService,
      LogLinesIoService logLinesIoService,
      TraceEventsEnricher traceEventsEnricher,
      Gson gson,
      ScheduledExecutorService updatesExecutor) {
    Preconditions.checkArgument(tracesIndexService != null, "tracesIndexService must not be null");
    Preconditions.checkArgument(fragmentsRenderer != null, "fragmentsRenderer must not be null");
    Preconditions.checkArgument(spanRowService != null, "spanRowService must not be null");
    Preconditions.checkArgument(
        exceptionInstanceRowService != null, "exceptionInstanceRowService must not be null");
    Preconditions.checkArgument(logLinesIoService != null, "logLinesIoService must not be null");
    Preconditions.checkArgument(
        traceEventsEnricher != null, "traceEventsEnricher must not be null");
    Preconditions.checkArgument(gson != null, "gson must not be null");
    Preconditions.checkArgument(updatesExecutor != null, "updatesExecutor must not be null");
    this.tracesIndexService = tracesIndexService;
    this.fragmentsRenderer = fragmentsRenderer;
    this.spanRowService = spanRowService;
    this.exceptionInstanceRowService = exceptionInstanceRowService;
    this.logLinesIoService = logLinesIoService;
    this.traceEventsEnricher = traceEventsEnricher;
    this.gson = gson;
    this.updatesExecutor = updatesExecutor;
  }

  @Override
  public SseEmitter openIndexStream(
      IndexLiveRequest page, HttpServletRequest request, HttpServletResponse response) {
    Preconditions.checkArgument(page != null, "page must not be null");
    Preconditions.checkArgument(
        page.getPageSize() >= 1, "page.pageSize must be >= 1: " + page.getPageSize());
    Preconditions.checkArgument(
        page.getScanLimit() >= 1, "page.scanLimit must be >= 1: " + page.getScanLimit());
    Preconditions.checkArgument(request != null, "request must not be null");
    Preconditions.checkArgument(response != null, "response must not be null");
    return openStream(
        new IndexPageWatch(
            tracesIndexService,
            fragmentsRenderer,
            logLinesIoService,
            updatesExecutor,
            BATCH_INTERVAL_MILLIS,
            page,
            request,
            response,
            this));
  }

  @Override
  public SseEmitter openTraceStream(
      TraceLiveRequest page, HttpServletRequest request, HttpServletResponse response) {
    Preconditions.checkArgument(page != null, "page must not be null");
    Preconditions.checkArgument(
        StringUtils.hasText(page.getTraceId()),
        "page.traceId must have text: " + page.getTraceId());
    Preconditions.checkArgument(
        page.getKnownEventCount() >= 0,
        "page.knownEventCount must be >= 0: " + page.getKnownEventCount());
    return openStream(
        new TracePageWatch(
            spanRowService,
            exceptionInstanceRowService,
            logLinesIoService,
            traceEventsEnricher,
            gson,
            updatesExecutor,
            BATCH_INTERVAL_MILLIS,
            page,
            this));
  }

  /**
   * Opens the stream of the page and makes it watch from now on, so that nothing the persister
   * stores while the first update of the stream is prepared escapes it.
   */
  private SseEmitter openStream(PageWatch watch) {
    // No timeout: the stream lasts as long as the page is shown, and it ends when the page goes
    // away
    SseEmitter emitter = new SseEmitter(0L);
    watches.add(watch);
    try {
      watch.start(emitter);
    } catch (RuntimeException e) {
      watches.remove(watch);
      throw e;
    }
    return emitter;
  }

  @Override
  public void eventsStored(List<PersistedEvent> events) {
    if (watches.isEmpty()) {
      return;
    }
    reportToWatches(ChangeBatch.ofEvents(events));
  }

  @Override
  public void spanRowsWritten(List<SpanRow> spanRows) {
    if (watches.isEmpty()) {
      return;
    }
    // The persister goes on changing the row objects: the watches get them as they were written
    List<SpanRow> writtenRows = new ArrayList<>(spanRows.size());
    for (SpanRow spanRow : spanRows) {
      writtenRows.add(copyOf(spanRow));
    }
    reportToWatches(ChangeBatch.ofRows(writtenRows));
  }

  @Override
  public void forget(PageWatch watch) {
    watches.remove(watch);
  }

  /**
   * Hands a report of the persister over to every watch; a watch which fails must not stop the
   * others.
   */
  private void reportToWatches(ChangeBatch report) {
    for (PageWatch watch : watches) {
      try {
        report.handOverTo(watch);
      } catch (RuntimeException e) {
        log.warn("Handing over what the persister stored to a page failed", e);
      }
    }
  }

  /** Returns a copy of the row with the values it holds now. */
  static SpanRow copyOf(SpanRow row) {
    SpanRow ret = new SpanRow();
    ret.setId(row.getId());
    ret.setParentSpanId(row.getParentSpanId());
    ret.setTraceId(row.getTraceId());
    ret.setStartedAt(row.getStartedAt());
    ret.setFinishedAt(row.getFinishedAt());
    ret.setServiceName(row.getServiceName());
    ret.setServiceVersion(row.getServiceVersion());
    ret.setNodeIp(row.getNodeIp());
    ret.setNodeName(row.getNodeName());
    ret.setAction(row.getAction());
    ret.setUserId(row.getUserId());
    ret.setIp(row.getIp());
    ret.setTenantId(row.getTenantId());
    ret.setHasException(row.isHasException());
    ret.setNoTraceId(row.isNoTraceId());
    return ret;
  }
}
