package org.dlog.webapp.controllers;

/** Holds what the user submits to change the password of an ingestion credential. */
public class IngestionCredentialPasswordRequest {
  private String password;

  /**
   * @return the entered password; {@code null} when the field was left out of the request
   */
  public String getPassword() {
    return password;
  }

  public void setPassword(String password) {
    this.password = password;
  }
}
