package org.dlog.webapp.inbound.via_own_server;

import org.dlog.webapp.inbound.via_own_server.dto.DLogNettyServerConfig;

public interface DLogNettyServerConfigLoader {

  /**
   * @return loaded config or default config
   */
  DLogNettyServerConfig load();
}
