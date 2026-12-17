package org.dlog.webapp.db.dao;

import org.dlog.webapp.db.rows.OwnCodePackageRow;
import org.summerb.easycrud.EasyCrudService;

public interface OwnCodePackageRowService extends EasyCrudService<Long, OwnCodePackageRow> {
  String TERM = "term.ownCodePackage";
}
