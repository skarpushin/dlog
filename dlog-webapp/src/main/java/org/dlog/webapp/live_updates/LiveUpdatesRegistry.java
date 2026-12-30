package org.dlog.webapp.live_updates;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.dlog.webapp.logs_persister.LogsPersistListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Keeps the pages of the WebUI which watch for what the persister stores, and streams to each of
 * them what it watches for. A page watches only while the user switched the live updates of the
 * page on; the stream ends when the page goes away.
 *
 * <p>The registry is what the persister reports to, see {@link LogsPersistListener}. While no page
 * watches, a report costs nothing more than a look at the list of pages.
 */
public interface LiveUpdatesRegistry extends LogsPersistListener {

  /**
   * Opens the stream of a traces index page and watches for the traces which arrive while the page
   * is shown. The stream first brings the table up to date: its first event carries the page as the
   * server renders it at that moment. Every later event carries the traces which were inserted or
   * changed since and which the filters of the page select, to go on top of the table, and the
   * lines of the page which change with them. A trace which the table shows already moves to the
   * top with its changed row; when the table is full, as many rows leave it at the bottom as
   * arrive.
   *
   * @param page what the page shows, and what its stream needs to render what arrives
   * @param request the request which carries the stream; the fragments of the page render their
   *     links against it
   * @param response the response of the request
   * @return the emitter which carries the stream to the page, never {@code null}
   * @throws RuntimeException when the page cannot be read to bring the table up to date
   */
  SseEmitter openIndexStream(
      IndexLiveRequest page, HttpServletRequest request, HttpServletResponse response);

  /**
   * Opens the stream of a trace page or span page and watches for the events and spans which the
   * trace stores while the page is shown. The stream first brings the page up to date: its first
   * event carries every span of the trace, and the events of the trace which were stored after the
   * ones the page holds. Every later event carries the spans which were added or changed since and
   * the events which were stored since. Each event carries as its id how many events of the trace
   * went out, so that a browser which connects again after its stream broke continues behind the
   * last event it received.
   *
   * @param page what the page shows, and how many events of the trace it holds
   * @param request the request which carries the stream
   * @param response the response of the request
   * @return the emitter which carries the stream to the page, never {@code null}
   * @throws RuntimeException when the stored lines of the trace cannot be read to bring the page up
   *     to date
   */
  SseEmitter openTraceStream(
      TraceLiveRequest page, HttpServletRequest request, HttpServletResponse response);
}
