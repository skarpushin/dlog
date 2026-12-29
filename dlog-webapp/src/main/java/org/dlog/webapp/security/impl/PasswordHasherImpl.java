package org.dlog.webapp.security.impl;

import org.dlog.webapp.security.PasswordHasher;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * Default {@link PasswordHasher}: hashes with bcrypt, which uses {@value #MAX_PASSWORD_BYTES} of
 * the UTF-8 bytes of a password and always produces a hash of 60 characters.
 */
public class PasswordHasherImpl implements PasswordHasher {

  private final BCryptPasswordEncoder encoder;

  public PasswordHasherImpl(BCryptPasswordEncoder encoder) {
    this.encoder = encoder;
  }

  @Override
  public String hash(String rawPassword) {
    return encoder.encode(rawPassword);
  }

  @Override
  public boolean matches(String rawPassword, String passwordHash) {
    return encoder.matches(rawPassword, passwordHash);
  }
}
