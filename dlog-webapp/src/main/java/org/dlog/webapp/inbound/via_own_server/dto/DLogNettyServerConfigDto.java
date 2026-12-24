package org.dlog.webapp.inbound.via_own_server.dto;

import java.util.List;
import java.util.Set;

public class DLogNettyServerConfigDto {
  private DLogNettyServerBindingConfigDto serverBindingConfig;
  private Set<String> restrictedToIps;
  private List<DLogNettyUserConfigDto> users;

  public Set<String> getRestrictedToIps() {
    return restrictedToIps;
  }

  public void setRestrictedToIps(Set<String> restrictedToIps) {
    this.restrictedToIps = restrictedToIps;
  }

  public List<DLogNettyUserConfigDto> getUsers() {
    return users;
  }

  public void setUsers(List<DLogNettyUserConfigDto> users) {
    this.users = users;
  }

  public DLogNettyServerBindingConfigDto getServerBindingConfig() {
    return serverBindingConfig;
  }

  public void setServerBindingConfig(DLogNettyServerBindingConfigDto serverBindingConfig) {
    this.serverBindingConfig = serverBindingConfig;
  }
}
