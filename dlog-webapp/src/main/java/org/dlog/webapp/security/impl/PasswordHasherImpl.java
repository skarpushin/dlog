package org.dlog.webapp.security.impl;

import org.dlog.webapp.security.PasswordHasher;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Default {@link PasswordHasher}: a Spring Security {@link PasswordEncoder} hashes the passwords
 * and checks them.
 */
public class PasswordHasherImpl implements PasswordHasher {

  private final PasswordEncoder encoder;

  public PasswordHasherImpl(PasswordEncoder encoder) {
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
