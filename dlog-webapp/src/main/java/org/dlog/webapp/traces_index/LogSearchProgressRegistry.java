package org.dlog.webapp.traces_index;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Keeps the log-contents searches of the traces index pages which pages watch. A page which can
 * watch its search passes an id it generated in the {@code search-id} parameter, and the request of
 * the page answers with the page before the search ran: the page then opens the stream of the
 * search under that id, which runs the search and carries its progress, every trace it finds and,
 * last, the lines which complete the page. The stream ends with the search, or earlier when the
 * page goes away, which makes the search stop.
 */
public interface LogSearchProgressRegistry {

  /**
   * Opens the stream of the search under the given id and runs the search on a thread of its own.
   * Opening a second stream under the same id stops the search of the first one.
   *
   * @param searchId the id which the page generated for the search; must have text and must not be
   *     longer than 64 characters
   * @param search the search to run
   * @param request the request which carries the stream; the fragments of the page render their
   *     links against it
   * @param response the response of the request
   * @return the emitter which carries the stream to the page, never {@code null}
   */
  SseEmitter openProgressStream(
      String searchId,
      LogSearchRequest search,
      HttpServletRequest request,
      HttpServletResponse response);

  /**
   * Makes the search under the given id stop once it analyzed the trace it is on, and end its
   * stream with the lines which complete the page. A search which is not running is left alone.
   */
  void stopSearch(String searchId);
}
