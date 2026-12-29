package org.dlog.webapp.db.dao;

import java.util.List;
import org.dlog.webapp.db.rows.FileShardBlockRow;

/** Inserts the rows of the block directory. */
public interface FileShardBlockRowDao {

  /**
   * Inserts the rows with one JDBC batch. The ids of the rows are not set.
   *
   * @param rows the rows to insert; an empty list inserts nothing
   */
  void insertBlocks(List<FileShardBlockRow> rows);
}
