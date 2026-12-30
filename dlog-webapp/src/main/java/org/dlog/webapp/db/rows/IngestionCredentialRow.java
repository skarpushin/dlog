package org.dlog.webapp.db.rows;

import java.util.Objects;
import org.summerb.easycrud.row.HasAutoincrementId;

/**
 * Represents a credential which allows a client to submit logs to this server. The client sends the
 * username and the password of a stored credential in the auth packet of its connection.
 */
public class IngestionCredentialRow implements HasAutoincrementId {
  private Long id;
  private String username;

  /**
   * Holds the stored password in the format of Spring Security's {@link
   * org.springframework.security.crypto.password.DelegatingPasswordEncoder}. It starts with the
   * {@code {id}} of the algorithm it is stored with. The Web UI always stores {@code {bcrypt}}
   * followed by a bcrypt hash.
   */
  private String passwordHash;

  @Override
  public Long getId() {
    return id;
  }

  @Override
  public void setId(Long id) {
    this.id = id;
  }

  public String getUsername() {
    return username;
  }

  public void setUsername(String username) {
    this.username = username;
  }

  public String getPasswordHash() {
    return passwordHash;
  }

  public void setPasswordHash(String passwordHash) {
    this.passwordHash = passwordHash;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof IngestionCredentialRow that)) {
      return false;
    }
    return Objects.equals(id, that.id)
        && Objects.equals(username, that.username)
        && Objects.equals(passwordHash, that.passwordHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(id, username, passwordHash);
  }
}
