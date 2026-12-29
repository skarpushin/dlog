package org.dlog.webapp.db.dao;

import java.util.List;
import org.dlog.webapp.db.rows.SpanRow;

/** Writes the span rows which the persister creates and refreshes. */
public interface SpanRowDao {

  /**
   * Inserts the span rows with one statement batch, in one transaction.
   *
   * @param rows the rows to insert; an empty list writes nothing
   * @throws RuntimeException when the rows cannot be inserted; the transaction is rolled back then
   */
  void createAll(List<SpanRow> rows);

  /**
   * Updates the span rows with one statement batch, in one transaction, like {@link
   * #update(SpanRow)} does for one row.
   *
   * @param rows the rows to update; an empty list writes nothing
   * @throws RuntimeException when the rows cannot be updated; the transaction is rolled back then
   */
  void updateAll(List<SpanRow> rows);

  void update(SpanRow row);
}
