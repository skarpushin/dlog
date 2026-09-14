package org.dlog.webapp.inbound.via_own_server;

import org.dlog.shared.dto.DLogCredentials;

public class UserAuthCheckNoOpImpl implements UserAuthCheck {

  @Override
  public boolean isCredentialsOk(DLogCredentials credentials) {
    return true;
  }

  @Override
  public boolean isIpWhitelistedForUser(String ip, String userName) {
    return true;
  }
}
