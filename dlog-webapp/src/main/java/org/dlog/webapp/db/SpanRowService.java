package org.dlog.webapp.db;

import java.util.List;
import org.dlog.webapp.db.rows.SpanRow;
import org.summerb.easycrud.EasyCrudService;
import org.summerb.easycrud.scaffold.SqlQuery;

public interface SpanRowService extends EasyCrudService<String, SpanRow> {
  String TERM = "term.span";

  @SqlQuery("SELECT DISTINCT service_name FROM spans")
  List<String> getServiceNames();

  /**
   * Finds the single bucket shared by all rows of the given trace. Returns {@code null} if the
   * trace has no rows.
   */
  @SqlQuery("SELECT bucket FROM spans WHERE trace_id = :traceId LIMIT 1")
  Long findTraceBucket(String traceId);
}
