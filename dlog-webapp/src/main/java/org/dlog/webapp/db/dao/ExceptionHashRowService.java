package org.dlog.webapp.db.dao;

import java.util.Collection;
import java.util.List;
import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.summerb.easycrud.EasyCrudService;
import org.summerb.easycrud.scaffold.SqlQuery;

public interface ExceptionHashRowService extends EasyCrudService<Long, ExceptionHashRow> {
  String TERM = "term.exceptionHash";

  /**
   * Finds the rows of the given exception hashes with one query.
   *
   * @param exceptionHashes hashes of the exceptions; must not be empty
   * @return the rows which exist, an empty list when none of the hashes has a row
   */
  @SqlQuery(
      """
      SELECT * FROM exception_hashes
      WHERE exception_hash IN (:exceptionHashes)
      """)
  List<ExceptionHashRow> findByExceptionHashes(Collection<String> exceptionHashes);
}
