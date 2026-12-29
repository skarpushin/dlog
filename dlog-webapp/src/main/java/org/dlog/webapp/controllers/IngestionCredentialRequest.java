package org.dlog.webapp.controllers;

/** Holds what the user submits to add an ingestion credential. */
public class IngestionCredentialRequest {
  private String username;
  private String password;

  /**
   * @return the entered username; {@code null} when the field was left out of the request
   */
  public String getUsername() {
    return username;
  }

  public void setUsername(String username) {
    this.username = username;
  }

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
