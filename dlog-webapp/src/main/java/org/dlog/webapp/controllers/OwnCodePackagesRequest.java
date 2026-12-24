package org.dlog.webapp.controllers;

/**
 * Holds what the user submits on the own-code-packages page: the base packages of the own code,
 * edited as free text with one package per line.
 */
public class OwnCodePackagesRequest {
  private String packages;

  /**
   * @return the entered packages, one per line; {@code null} when the field was left out of the
   *     request
   */
  public String getPackages() {
    return packages;
  }

  public void setPackages(String packages) {
    this.packages = packages;
  }
}
