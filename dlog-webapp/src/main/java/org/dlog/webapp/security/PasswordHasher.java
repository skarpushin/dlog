package org.dlog.webapp.security;

/**
 * Hashes passwords for storage and checks a plain password against a stored password. A stored
 * password is in the format of Spring Security's {@link
 * org.springframework.security.crypto.password.DelegatingPasswordEncoder}. It starts with the
 * {@code {id}} of the algorithm it is stored with, and that id decides how a plain password is
 * checked against it. The check is deliberately slow when the algorithm is bcrypt, so a caller
 * which serves connections runs it away from the threads which read them.
 */
public interface PasswordHasher {

  /**
   * Holds how many bytes of a password take part in its hash. A password must not be longer, or two
   * passwords would share a hash as soon as their first bytes are the same.
   */
  int MAX_PASSWORD_BYTES = 72;

  /**
   * Hashes the given plain password for storage. The password is always stored with bcrypt, which
   * uses at most {@value #MAX_PASSWORD_BYTES} of the UTF-8 bytes of a password. The hash is salted,
   * so the same password hashes to a different value every time.
   *
   * @return the password to store, which is {@code {bcrypt}} followed by its bcrypt hash
   */
  String hash(String rawPassword);

  /**
   * Checks the given plain password against a stored password. Every algorithm which the delegating
   * password encoder knows is accepted, so a password which was stored by other means than {@link
   * #hash} is checked too, a password stored as plain text behind {@code {noop}} included.
   *
   * @return {@code true} only when the given plain password is the one the stored password was
   *     built from
   * @throws IllegalArgumentException when the stored password starts with no {@code {id}} or with
   *     the {@code {id}} of an algorithm which is not known
   */
  boolean matches(String rawPassword, String passwordHash);
}
