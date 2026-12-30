package org.dlog.webapp.live_updates.impl;

import com.google.common.base.Preconditions;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import org.dlog.webapp.db.rows.SpanRow;
import org.dlog.webapp.live_updates.IndexLiveRequest;
import org.dlog.webapp.live_updates.IndexLiveRowsDto;
import org.dlog.webapp.live_updates.IndexLiveSyncDto;
import org.dlog.webapp.logs_persister.LogLinesIoService;
import org.dlog.webapp.logs_persister.PersistedEvent;
import org.dlog.webapp.traces_index.IndexFragmentsRenderer;
import org.dlog.webapp.traces_index.LogSearchProgressNoOpImpl;
import org.dlog.webapp.traces_index.LogSearchText;
import org.dlog.webapp.traces_index.SpansListDto;
import org.dlog.webapp.traces_index.TracesIndexService;
import org.dlog.webapp.utils.HumanReadableDuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * One traces index page which watches for the traces which arrive while it is shown, see {@link
 * org.dlog.webapp.live_updates.LiveUpdatesRegistry#openIndexStream}. It keeps the content of the
 * page as the page shows it, which is what the lines around the table are rendered from: a trace
 * which fits the filters of the page goes on top of the table, and when the table is full its
 * bottom row makes room for it.
 *
 * <p>The rows come from the database, the way the page itself reads them: the persister reports a
 * row when it writes it, and the page selects among the reported rows with the query of the page. A
 * page which searches the log contents checks each of its candidates on its own: the events the
 * persister stored, and the lines which were stored before the page watched, which it reads once
 * per trace.
 */
final class IndexPageWatch extends PageWatch {

  private static final Logger log = LoggerFactory.getLogger(IndexPageWatch.class);

  private static final String SYNC_EVENT = "sync";
  private static final String ROWS_EVENT = "rows";

  private final TracesIndexService tracesIndexService;
  private final IndexFragmentsRenderer fragmentsRenderer;
  private final LogLinesIoService logLinesIoService;
  private final HttpServletRequest request;
  private final HttpServletResponse response;
  private final IndexLiveRequest page;

  /** Holds the text of the log-contents filter of the page; {@code null} when it has none. */
  private final LogSearchText searchText;

  /** Holds the rows of the table, newest first, as the page shows them. */
  private final Deque<SpanRow> shownRows = new ArrayDeque<>();

  /**
   * Holds the content of the page as the page shows it, which the lines around the table render
   * from.
   */
  private SpansListDto result;

  /**
   * Holds, by trace id, whether the log contents of a trace contain the text, for every trace whose
   * stored lines were searched for it.
   */
  private final Map<String, Boolean> textFoundByTraceId = new HashMap<>();

  IndexPageWatch(
      TracesIndexService tracesIndexService,
      IndexFragmentsRenderer fragmentsRenderer,
      LogLinesIoService logLinesIoService,
      ScheduledExecutorService executor,
      long batchIntervalMillis,
      IndexLiveRequest page,
      HttpServletRequest request,
      HttpServletResponse response,
      WatchRegistry watchRegistry) {
    super(executor, batchIntervalMillis, watchRegistry);
    Preconditions.checkArgument(tracesIndexService != null, "tracesIndexService must not be null");
    Preconditions.checkArgument(fragmentsRenderer != null, "fragmentsRenderer must not be null");
    Preconditions.checkArgument(logLinesIoService != null, "logLinesIoService must not be null");
    Preconditions.checkArgument(page != null, "page must not be null");
    Preconditions.checkArgument(request != null, "request must not be null");
    Preconditions.checkArgument(response != null, "response must not be null");
    this.tracesIndexService = tracesIndexService;
    this.fragmentsRenderer = fragmentsRenderer;
    this.logLinesIoService = logLinesIoService;
    this.page = page;
    this.request = request;
    this.response = response;
    this.searchText =
        tracesIndexService.searchesLogContents(page.getFilters())
            ? new LogSearchText(page.getFilters().getFilterByLogContains())
            : null;
  }

  /** Sends the page as the server renders it at this moment, which brings the table up to date. */
  @Override
  void sendPageState() {
    result = findPage();
    for (SpanRow row : result.getItems()) {
      shownRows.addLast(row);
      if (searchText != null) {
        // The search selected the trace because its log contents contain the text
        textFoundByTraceId.put(row.getTraceId(), true);
      }
    }
    IndexLiveSyncDto sync = new IndexLiveSyncDto();
    sync.setRowsHtml(renderRows(result.getItems()));
    sync.setSummaryHtml(renderSummaryContent());
    sync.setFooterHtml(renderFooter());
    sendEvent(SseEmitter.event().name(SYNC_EVENT).data(sync, MediaType.APPLICATION_JSON));
  }

  /** Collects the stored events, which only a page searching the log contents has to look at. */
  @Override
  void eventsStored(List<PersistedEvent> events) {
    if (searchText != null) {
      super.eventsStored(events);
    }
  }

  /**
   * Sends the traces which arrived or changed: every reported row which the filters of the page
   * select goes on top of the table, a shown row which the filters select no longer leaves it, and
   * the table keeps the size of a page.
   */
  @Override
  protected void sendUpdate(List<ChangeBatch> batches) {
    Set<String> writtenSpanIds = spanIdsWrittenIn(batches);
    if (writtenSpanIds.isEmpty()) {
      return;
    }
    List<SpanRow> selectedRows =
        tracesIndexService.findSpansAmong(page.getFilters(), writtenSpanIds);
    List<SpanRow> fittingRows =
        searchText == null ? selectedRows : rowsOfTracesWithText(selectedRows, batches);
    IndexLiveRowsDto update = showRows(fittingRows, writtenSpanIds);
    if (update == null) {
      return;
    }
    update.setSummaryHtml(renderSummaryContent());
    update.setFooterHtml(renderFooter());
    sendEvent(SseEmitter.event().name(ROWS_EVENT).data(update, MediaType.APPLICATION_JSON));
  }

  /** Returns the page as the page request builds it, searched log contents included. */
  private SpansListDto findPage() {
    if (searchText == null) {
      return tracesIndexService.findNewestSpans(page.getFilters(), page.getPageSize());
    }
    return tracesIndexService.searchLogContents(
        page.getFilters(),
        page.getPageSize(),
        page.getScanLimit(),
        LogSearchProgressNoOpImpl.INSTANCE);
  }

  /** Returns the ids of the span rows which the batches hold. */
  private static Set<String> spanIdsWrittenIn(List<ChangeBatch> batches) {
    Set<String> ret = new LinkedHashSet<>();
    for (ChangeBatch batch : batches) {
      for (SpanRow row : batch.getSpanRows()) {
        ret.add(row.getId());
      }
    }
    return ret;
  }

  /**
   * Returns the rows whose trace contains the text of the log-contents filter. An event which the
   * persister just stored counts, and so do the lines which were stored before: they are read once
   * per trace, and the outcome is remembered.
   */
  private List<SpanRow> rowsOfTracesWithText(List<SpanRow> rows, List<ChangeBatch> batches) {
    Map<String, List<PersistedEvent>> eventsByTraceId = new HashMap<>();
    for (ChangeBatch batch : batches) {
      for (PersistedEvent event : batch.getEvents()) {
        eventsByTraceId
            .computeIfAbsent(event.getEvent().getTraceId(), traceId -> new ArrayList<>())
            .add(event);
      }
    }
    List<SpanRow> ret = new ArrayList<>();
    for (SpanRow row : rows) {
      String traceId = row.getTraceId();
      if (traceContainsText(traceId, eventsByTraceId.getOrDefault(traceId, List.of()))) {
        ret.add(row);
      }
    }
    return ret;
  }

  /**
   * Tells whether the log contents of the trace contain the text. The stored events come from the
   * batches which are being handled; the lines stored before the page watched are read the first
   * time the trace is asked about, and what they hold is remembered.
   */
  private boolean traceContainsText(String traceId, List<PersistedEvent> storedEvents) {
    Boolean foundBefore = textFoundByTraceId.get(traceId);
    if (foundBefore != null && foundBefore) {
      return true;
    }
    for (PersistedEvent storedEvent : storedEvents) {
      if (searchText.isIn(storedEvent.getEvent())) {
        textFoundByTraceId.put(traceId, true);
        return true;
      }
    }
    if (foundBefore != null) {
      return false;
    }
    boolean found = storedLinesContainText(traceId);
    textFoundByTraceId.put(traceId, found);
    return found;
  }

  /** Tells whether any stored line of the trace contains the text of the log-contents filter. */
  private boolean storedLinesContainText(String traceId) {
    boolean[] found = {false};
    logLinesIoService.pumpJson(
        traceId,
        line -> {
          if (!searchText.mayBeIn(line)) {
            return true;
          }
          try {
            if (searchText.findEventIn(line) != null) {
              found[0] = true;
              return false;
            }
          } catch (Exception e) {
            log.warn("Error during log content search of trace {}", traceId, e);
          }
          return true;
        });
    return found[0];
  }

  /**
   * Moves the rows on top of the table, drops the shown rows which fit the filters no longer, and
   * keeps the table at the size of a page. Returns what the page has to change, or {@code null}
   * when nothing of the table changes.
   *
   * @param fittingRows the rows which the filters select, newest first
   * @param writtenSpanIds the ids of every span row which the persister wrote
   */
  private IndexLiveRowsDto showRows(List<SpanRow> fittingRows, Set<String> writtenSpanIds) {
    List<String> removedSpanIds = removeRowsWhichFitNoLonger(fittingRows, writtenSpanIds);
    if (removedSpanIds.isEmpty() && fittingRows.isEmpty()) {
      return null;
    }
    // The rows beyond a full table would leave it at once, so only as many as a page holds arrive
    List<SpanRow> insertedRows =
        fittingRows.subList(0, Math.min(fittingRows.size(), page.getPageSize()));
    Set<String> insertedSpanIds = new HashSet<>();
    for (SpanRow row : insertedRows) {
      insertedSpanIds.add(row.getId());
    }
    shownRows.removeIf(shownRow -> insertedSpanIds.contains(shownRow.getId()));
    // Oldest first, so that the newest row ends up on top
    for (int i = insertedRows.size() - 1; i >= 0; i--) {
      shownRows.addFirst(insertedRows.get(i));
    }
    int removedBottomRows = 0;
    while (shownRows.size() > page.getPageSize()) {
      shownRows.removeLast();
      removedBottomRows++;
    }
    describeShownRows(removedBottomRows);

    IndexLiveRowsDto update = new IndexLiveRowsDto();
    update.setInsertedRowsHtml(renderRows(insertedRows));
    update.setRemovedSpanIds(removedSpanIds);
    update.setRemovedBottomRows(removedBottomRows);
    return update;
  }

  /**
   * Removes the shown rows which the persister wrote and which the filters select no longer, and
   * returns their span ids.
   */
  private List<String> removeRowsWhichFitNoLonger(
      List<SpanRow> fittingRows, Set<String> writtenSpanIds) {
    Set<String> fittingSpanIds = new HashSet<>();
    for (SpanRow row : fittingRows) {
      fittingSpanIds.add(row.getId());
    }
    List<String> ret = new ArrayList<>();
    Iterator<SpanRow> shownRowsIterator = shownRows.iterator();
    while (shownRowsIterator.hasNext()) {
      SpanRow shownRow = shownRowsIterator.next();
      if (writtenSpanIds.contains(shownRow.getId()) && !fittingSpanIds.contains(shownRow.getId())) {
        shownRowsIterator.remove();
        ret.add(shownRow.getId());
      }
    }
    return ret;
  }

  /** Updates the content of the page with the rows which the table shows now. */
  private void describeShownRows(int removedBottomRows) {
    result.setItems(new ArrayList<>(shownRows));
    // Rows which left a full table at the bottom are older than the table now shows
    result.setHasMore(result.isHasMore() || removedBottomRows > 0);
    result.setDisplayedTimeSpan(null);
    result.setOlderThanFinishedAt(0);
    result.setOlderThanSpanId(null);
    if (!shownRows.isEmpty()) {
      SpanRow newestRow = shownRows.getFirst();
      SpanRow oldestRow = shownRows.getLast();
      result.setDisplayedTimeSpan(
          HumanReadableDuration.format(newestRow.getFinishedAt() - oldestRow.getFinishedAt()));
      if (result.isHasMore()) {
        result.setOlderThanFinishedAt(oldestRow.getFinishedAt());
        result.setOlderThanSpanId(oldestRow.getId());
      }
    }
  }

  /** Returns the rows, each rendered as the page renders it. */
  private List<String> renderRows(List<SpanRow> rows) {
    List<String> ret = new ArrayList<>(rows.size());
    for (SpanRow row : rows) {
      ret.add(
          fragmentsRenderer.renderTraceRow(
              row,
              page.getFilters().getTimezone(),
              page.getFilters().isShowNonRootSpans(),
              request,
              response));
    }
    return ret;
  }

  private String renderSummaryContent() {
    return fragmentsRenderer.renderSummaryContent(result, page.getScanLimit(), request, response);
  }

  private String renderFooter() {
    return fragmentsRenderer.renderFooter(result, page.getQuerySuffix(), null, request, response);
  }
}
