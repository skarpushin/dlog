package org.dlog.shared.netty;

import com.google.common.base.Preconditions;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.shared.dto.LogEventData;

public final class DLogCredentialsMapper {
  public static final String AUTH_PACKET = "auth-packet";

  private DLogCredentialsMapper() {}

  public static LogEventData map(DLogCredentials dLogCredentials) {
    LogEventData ret = new LogEventData();
    ret.setTraceId(AUTH_PACKET);
    ret.setUser(dLogCredentials.getUser());
    ret.setMessage(dLogCredentials.getPassword());
    return ret;
  }

  public static DLogCredentials map(LogEventData logEventData) {
    Preconditions.checkArgument(logEventData != null, "logEventData required");
    Preconditions.checkArgument(
        AUTH_PACKET.equals(logEventData.getTraceId()), "Packet is not marked as auth packet");
    DLogCredentials ret = new DLogCredentials();
    ret.setUser(logEventData.getUser());
    ret.setPassword(logEventData.getMessage());
    return ret;
  }
}
