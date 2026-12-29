package org.dlog.webapp.inbound.via_own_server;

import java.util.List;
import org.dlog.webapp.db.rows.IngestionCredentialRow;
import org.dlog.webapp.db.validation.IngestionCredentialRowValidation;
import org.dlog.webapp.security.PasswordHasher;
import org.summerb.easycrud.exceptions.EntityNotFoundException;
import org.summerb.validation.ValidationException;

/**
 * The credentials which allow a client to submit logs to this server. They are kept in the database
 * and managed through the Web UI. A change applies to every connection which authenticates from
 * then on, also on the other nodes of a deployment, because {@link UserAuthCheck} reads the
 * database for every authentication.
 */
public interface IngestionCredentials {

  /**
   * @return every stored credential, ordered by username; empty when none is stored, never {@code
   *     null}
   */
  List<IngestionCredentialRow> findAll();

  /**
   * Stores a new credential with the given username and password.
   *
   * @throws ValidationException when the username is blank, contains whitespace, is longer than
   *     {@link IngestionCredentialRowValidation#MAX_USERNAME_LENGTH} characters or is used by
   *     another credential already, or when the password is blank or longer than {@link
   *     PasswordHasher#MAX_PASSWORD_BYTES} bytes; nothing is stored then
   */
  IngestionCredentialRow add(String username, String password);

  /**
   * Replaces the password of the credential with the given id.
   *
   * @throws EntityNotFoundException when no credential has the given id
   * @throws ValidationException when the password is blank or longer than {@link
   *     PasswordHasher#MAX_PASSWORD_BYTES} bytes; the password stays as it was then
   */
  void changePassword(long id, String password);

  /**
   * Deletes the credential with the given id. Connections which authenticated with it stay open;
   * the credential is refused from the next authentication on.
   *
   * @throws EntityNotFoundException when no credential has the given id
   */
  void delete(long id);
}
