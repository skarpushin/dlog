package org.dlog.webapp.inbound.via_own_server.dto;

import java.util.List;
import java.util.Set;

public class DLogNettyServerConfig {
  private DLogNettyServerBindingConfig serverBindingConfig;
  private Set<String> restrictedToIps;
  private List<DLogNettyUserConfig> users;

  public Set<String> getRestrictedToIps() {
    return restrictedToIps;
  }

  public void setRestrictedToIps(Set<String> restrictedToIps) {
    this.restrictedToIps = restrictedToIps;
  }

  public List<DLogNettyUserConfig> getUsers() {
    return users;
  }

  public void setUsers(List<DLogNettyUserConfig> users) {
    this.users = users;
  }

  public DLogNettyServerBindingConfig getServerBindingConfig() {
    return serverBindingConfig;
  }

  public void setServerBindingConfig(DLogNettyServerBindingConfig serverBindingConfig) {
    this.serverBindingConfig = serverBindingConfig;
  }
}
