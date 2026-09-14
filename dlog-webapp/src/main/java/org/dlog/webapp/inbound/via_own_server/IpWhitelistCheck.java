package org.dlog.webapp.inbound.via_own_server;

public interface IpWhitelistCheck {
  boolean isWhitelisted(String ip);
}
