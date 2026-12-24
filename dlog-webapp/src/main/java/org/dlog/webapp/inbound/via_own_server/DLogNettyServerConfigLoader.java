package org.dlog.webapp.inbound.via_own_server;

import org.dlog.webapp.inbound.via_own_server.dto.DLogNettyServerConfigDto;

public interface DLogNettyServerConfigLoader {

  /** Loads the server config. Returns the default config when the config file does not exist. */
  DLogNettyServerConfigDto load();
}
