package org.dlog.webapp.inbound.via_own_server.dto;

import java.util.Set;

public class DLogNettyUserConfigDto {
  private String name;
  private String password;
  private Set<String> restrictedToIps;

  public Set<String> getRestrictedToIps() {
    return restrictedToIps;
  }

  public void setRestrictedToIps(Set<String> restrictedToIps) {
    this.restrictedToIps = restrictedToIps;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public String getPassword() {
    return password;
  }

  public void setPassword(String password) {
    this.password = password;
  }
}
