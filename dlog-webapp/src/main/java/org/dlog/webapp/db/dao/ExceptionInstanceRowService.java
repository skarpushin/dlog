package org.dlog.webapp.db.dao;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.summerb.easycrud.EasyCrudService;
import org.summerb.easycrud.scaffold.SqlQuery;
import org.summerb.utils.easycrud.api.dto.Top;

public interface ExceptionInstanceRowService extends EasyCrudService<Long, ExceptionInstanceRow> {
  String TERM = "term.exceptionInstance";

  @SqlQuery(
      """
          SELECT exception_instances.exception_id as exception_id, count(exception_instances.id) as count
          FROM exception_instances
          WHERE exception_instances.seen_at >= :since
          GROUP BY exception_instances.exception_id
      """)
  List<ExceptionCount> getExceptionCountsSince(long since);

  @SqlQuery(
      """
          SELECT DISTINCT exception_instances.exception_id as exception_id, exception_instances.user_id as str
          FROM exception_instances
          WHERE
            exception_instances.seen_at >= :since
            AND exception_instances.user_id IS NOT NULL
      """)
  List<AffectedString> getAffectedUsersSince(long since);

  @SqlQuery(
      """
          SELECT DISTINCT exception_instances.exception_id as exception_id, exception_instances.service_name as str
          FROM exception_instances
          WHERE
            exception_instances.seen_at >= :since
            AND exception_instances.service_name IS NOT NULL
      """)
  List<AffectedString> getAffectedServicesSince(long since);

  /**
   * Returns, by span id, the exception hash of the newest exception instance of each span of the
   * trace which recorded one, looked at the newest hundred instances of the trace.
   *
   * @param traceId the trace
   * @return the ids of the exception hash rows by span id; an empty map when the trace recorded no
   *     exception
   */
  default Map<String, Long> findNewestExceptionIdsBySpanId(String traceId) {
    List<ExceptionInstanceRow> instances =
        query()
            .eq(ExceptionInstanceRow::getTraceId, traceId)
            .find(new Top(100), orderBy(ExceptionInstanceRow::getSeenAt).desc())
            .getItems();
    Map<String, Long> ret = new HashMap<>();
    for (ExceptionInstanceRow instance : instances) {
      ret.putIfAbsent(instance.getSpanId(), instance.getExceptionId());
    }
    return ret;
  }
}
