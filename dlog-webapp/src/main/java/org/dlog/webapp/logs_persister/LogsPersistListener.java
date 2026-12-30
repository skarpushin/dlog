package org.dlog.webapp.logs_persister;

import java.util.List;
import org.dlog.webapp.db.rows.SpanRow;

/**
 * Receives what the persister stored, see {@link LogsPersistService}: the events whose lines it
 * stored and the span rows it wrote to the database.
 *
 * <p>The persister calls both methods on the thread which persisted, while it holds the lock of the
 * shard, so a method has to return at once and must not throw: the persistence of an event must
 * neither wait for what is done with the report nor fail because of it.
 */
public interface LogsPersistListener {

  /**
   * Reports the events whose lines were stored, in the order in which the batch held them.
   *
   * @param events the stored events of one batch; it is never {@code null} and never empty
   */
  void eventsStored(List<PersistedEvent> events);

  /**
   * Reports the span rows which were inserted or updated: a row is reported when the first event of
   * its span created it and every time a refresh of the row was written, with the values it was
   * written with.
   *
   * @param rows the rows as they were written; the list is never {@code null} and never empty. The
   *     persister goes on using the row objects, so a listener which keeps them has to copy them
   */
  void spanRowsWritten(List<SpanRow> rows);
}
