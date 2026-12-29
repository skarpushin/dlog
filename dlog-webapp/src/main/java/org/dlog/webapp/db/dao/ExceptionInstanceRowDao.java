package org.dlog.webapp.db.dao;

import java.util.List;
import org.dlog.webapp.db.rows.ExceptionInstanceRow;

/** Inserts the exception instance rows which the persister records. */
public interface ExceptionInstanceRowDao {

  /**
   * Inserts the rows with one statement batch, in one transaction.
   *
   * @param rows the rows to insert; an empty list inserts nothing
   * @throws RuntimeException when the rows cannot be inserted; the transaction is rolled back then
   */
  void insertAll(List<ExceptionInstanceRow> rows);
}
