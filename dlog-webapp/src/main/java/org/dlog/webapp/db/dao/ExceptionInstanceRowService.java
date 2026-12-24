package org.dlog.webapp.db.dao;

import java.util.List;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;
import org.summerb.easycrud.EasyCrudService;
import org.summerb.easycrud.scaffold.SqlQuery;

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
}
