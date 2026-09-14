package org.dlog.webapp.db.dao;

import org.dlog.webapp.db.rows.ExceptionHashRow;
import org.summerb.easycrud.EasyCrudService;

public interface ExceptionHashRowService extends EasyCrudService<Long, ExceptionHashRow> {
  String TERM = "term.exceptionHash";
}
