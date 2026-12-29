package org.dlog.webapp.db;

import java.util.Collection;
import java.util.List;
import org.dlog.webapp.db.rows.SpanRow;
import org.summerb.easycrud.EasyCrudService;
import org.summerb.easycrud.scaffold.SqlQuery;

public interface SpanRowService extends EasyCrudService<String, SpanRow> {
  String TERM = "term.span";

  @SqlQuery("SELECT DISTINCT service_name FROM spans")
  List<String> getServiceNames();

  /**
   * Finds the span rows with the given ids with one query.
   *
   * @param spanIds ids of the spans; must not be empty
   * @return the rows which exist, an empty list when none of the spans has a row
   */
  @SqlQuery("""
      SELECT * FROM spans
      WHERE id IN (:spanIds)
      """)
  List<SpanRow> findBySpanIds(Collection<String> spanIds);
}
