package org.dlog.webapp.inbound.via_own_server;

import com.google.common.base.Preconditions;
import java.util.Set;
import org.springframework.util.CollectionUtils;

public class IpWhitelistCheckImpl implements IpWhitelistCheck {
  private final Set<String> restrictedToIps;

  public IpWhitelistCheckImpl(Set<String> restrictedToIps) {
    Preconditions.checkArgument(
        !CollectionUtils.isEmpty(restrictedToIps), "restrictedToIps required");
    this.restrictedToIps = restrictedToIps;
  }

  @Override
  public boolean isWhitelisted(String ip) {
    return restrictedToIps.contains(ip);
  }
}
