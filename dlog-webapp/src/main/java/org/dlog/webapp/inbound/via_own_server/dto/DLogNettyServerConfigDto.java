package org.dlog.webapp.inbound.via_own_server.dto;

import java.util.List;
import java.util.Set;

// TBD: Need to move config into DB and also make couple adjustments
public class DLogNettyServerConfigDto {
  // TBD: Move to key-value properties table in DB
  private DLogNettyServerBindingConfigDto serverBindingConfig;

  // TBD: Move to own table: whitelisted_ips (should support individual IPs, ranges and CIDR)
  private Set<String> restrictedToIps;

  // TBD: Move to separate table clients (name, login, password, allowed_ips_csv)
  // allowed_ips_csv -- custom type StringList and support via SqlOverride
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
