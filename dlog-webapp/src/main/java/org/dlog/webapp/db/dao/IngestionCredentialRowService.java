package org.dlog.webapp.db.dao;

import org.dlog.webapp.db.rows.IngestionCredentialRow;
import org.summerb.easycrud.EasyCrudService;

public interface IngestionCredentialRowService
    extends EasyCrudService<Long, IngestionCredentialRow> {
  String TERM = "term.ingestionCredential";

  /**
   * Finds a credential by its username.
   *
   * @return the credential of that username, or {@code null} when no credential has it
   */
  default IngestionCredentialRow findByUsername(String username) {
    return query().eq(IngestionCredentialRow::getUsername, username).findOne();
  }
}
