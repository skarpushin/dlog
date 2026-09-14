package org.dlog.webapp.inbound.via_own_server;

public class IpWhitelistCheckNoOpImpl implements IpWhitelistCheck {

  @Override
  public boolean isWhitelisted(String ip) {
    return true;
  }
}
