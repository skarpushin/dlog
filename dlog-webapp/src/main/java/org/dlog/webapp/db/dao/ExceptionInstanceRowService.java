package org.dlog.webapp.db.dao;

import java.util.List;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.summerb.easycrud.EasyCrudService;
import org.summerb.easycrud.scaffold.SqlQuery;

public interface ExceptionInstanceRowService extends EasyCrudService<Long, ExceptionInstanceRow> {
  String TERM = "term.exceptionInstance";

  @SqlQuery(
      """
          SELECT inst.exception_id as exception_id, count(inst.id) as count
          FROM exception_instances inst
          WHERE inst.seen_at >= :since
          GROUP BY inst.exception_id
      """)
  List<ExceptionCount> getExceptionCounts(long since);

  @SqlQuery(
      """
          SELECT DISTINCT inst.exception_id as exception_id, inst.user_id as str
          FROM exception_instances inst
          WHERE
            inst.seen_at >= :since
            AND inst.user_id IS NOT NULL
      """)
  List<AffectedString> getAffectedUsers(long since);

  @SqlQuery(
      """
          SELECT DISTINCT inst.exception_id as exception_id, inst.service_name as str
          FROM exception_instances inst
          WHERE
            inst.seen_at >= :since
            AND inst.service_name IS NOT NULL
      """)
  List<AffectedString> getAffectedServices(long since);
}
