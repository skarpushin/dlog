package org.dlog.webapp.inbound.via_own_server;

import org.dlog.shared.dto.DLogCredentials;

/**
 * Checks the credentials which a client sends in the auth packet of its connection against the
 * credentials stored for the ingestion of logs.
 */
public interface UserAuthCheck {

  /**
   * Tells whether the given credentials are those of a stored credential. The check reads the
   * database and verifies a password hash, which takes tens of milliseconds.
   *
   * @return {@code true} only when a credential of that username is stored and its password is the
   *     given one; {@code false} for an unknown username, a wrong password and {@code null}
   *     credentials
   * @throws RuntimeException when the stored credentials cannot be read
   */
  boolean isCredentialsOk(DLogCredentials credentials);
}
