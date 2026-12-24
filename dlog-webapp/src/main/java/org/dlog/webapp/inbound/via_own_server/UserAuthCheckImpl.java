package org.dlog.webapp.inbound.via_own_server;

import com.google.common.base.Preconditions;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.webapp.inbound.via_own_server.dto.DLogNettyUserConfigDto;
import org.springframework.util.CollectionUtils;

public class UserAuthCheckImpl implements UserAuthCheck {

  private final Map<String, DLogNettyUserConfigDto> users;

  public UserAuthCheckImpl(List<DLogNettyUserConfigDto> users) {
    Preconditions.checkArgument(!CollectionUtils.isEmpty(users), "users config required");
    this.users = users.stream().collect(Collectors.toMap(DLogNettyUserConfigDto::getName, v -> v));
  }

  @Override
  public boolean isCredentialsOk(DLogCredentials credentials) {
    if (credentials == null || credentials.getUser() == null) {
      return false;
    }

    DLogNettyUserConfigDto user = users.get(credentials.getUser());
    if (user == null) {
      return false;
    }

    return Objects.equals(user.getPassword(), credentials.getPassword());
  }

  @Override
  public boolean isIpWhitelistedForUser(String ip, String userName) {
    if (ip == null || userName == null) {
      return false;
    }

    DLogNettyUserConfigDto user = users.get(userName);
    if (user == null) {
      return false;
    }

    if (CollectionUtils.isEmpty(user.getRestrictedToIps())) {
      return true;
    }

    return user.getRestrictedToIps().contains(ip);
  }
}
