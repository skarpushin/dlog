package org.dlog.resilience;

import java.io.IOException;

/** Thrown when DLog Web UI rejects the login credentials. */
public class DLogAuthenticationException extends IOException {
  public DLogAuthenticationException(String message) {
    super(message);
  }
}
