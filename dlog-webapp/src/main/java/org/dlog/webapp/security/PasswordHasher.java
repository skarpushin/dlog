package org.dlog.webapp.security;

/**
 * Hashes passwords for storage and checks a plain password against a stored hash. The check is
 * deliberately slow, so a caller which serves connections runs it away from the threads which read
 * them.
 */
public interface PasswordHasher {

  /**
   * Holds how many bytes of a password take part in its hash. A password must not be longer, or two
   * passwords would share a hash as soon as their first bytes are the same.
   */
  int MAX_PASSWORD_BYTES = 72;

  /**
   * Hashes the given plain password for storage. The hash is salted, so the same password hashes to
   * a different value every time.
   *
   * @return the hash to store
   */
  String hash(String rawPassword);

  /**
   * @return {@code true} only when the given plain password is the one the hash was built from
   */
  boolean matches(String rawPassword, String passwordHash);
}
