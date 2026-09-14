package org.dlog.webapp.inbound.via_own_server;

import org.dlog.shared.dto.DLogCredentials;

public interface UserAuthCheck {
  boolean isCredentialsOk(DLogCredentials credentials);

  boolean isIpWhitelistedForUser(String ip, String userName);
}
