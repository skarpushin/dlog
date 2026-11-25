package org.dlog.webapp.config;

import java.io.File;
import java.util.List;
import java.util.Set;
import org.dlog.shared.io.LogEventDataIoGsonImpl;
import org.dlog.webapp.inbound.via_own_server.DLogNettyServer;
import org.dlog.webapp.inbound.via_own_server.DLogNettyServerConfigLoader;
import org.dlog.webapp.inbound.via_own_server.IpWhitelistCheck;
import org.dlog.webapp.inbound.via_own_server.IpWhitelistCheckImpl;
import org.dlog.webapp.inbound.via_own_server.IpWhitelistCheckNoOpImpl;
import org.dlog.webapp.inbound.via_own_server.UserAuthCheck;
import org.dlog.webapp.inbound.via_own_server.UserAuthCheckImpl;
import org.dlog.webapp.inbound.via_own_server.UserAuthCheckNoOpImpl;
import org.dlog.webapp.inbound.via_own_server.dto.DLogNettyServerConfig;
import org.dlog.webapp.inbound.via_own_server.dto.DLogNettyUserConfig;
import org.dlog.webapp.inbound.via_own_server.impl.DLogNettyServerConfigLoaderFileImpl;
import org.dlog.webapp.logs_persister.LogsPersistService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.CollectionUtils;

@Configuration
public class OwnNetworkServerConfig {
  private final Logger log = LoggerFactory.getLogger(getClass());

  @Bean
  DLogNettyServerConfigLoader dLogNettyServerConfigLoader(
      @Value("${netty.server.config.file-location}") String fileLocation) {
    return new DLogNettyServerConfigLoaderFileImpl(new File(fileLocation));
  }

  @Bean
  DLogNettyServer nettyServer(
      DLogNettyServerConfigLoader dLogNettyServerConfigLoader,
      LogsPersistService logsPersistService,
      @Value("${logs-persist.shards:4}") int persistShards,
      @Value("${logs-persist.max-batch:100}") int persistMaxBatch) {

    DLogNettyServerConfig config = dLogNettyServerConfigLoader.load();

    DLogNettyServer server =
        new DLogNettyServer(
            config.getServerBindingConfig(),
            new LogEventDataIoGsonImpl(),
            buildIpWhiteListCheck(config.getRestrictedToIps()),
            buildUserCheck(config.getUsers()),
            logsPersistService,
            persistShards,
            persistMaxBatch);
    server.start();
    return server;
  }

  private UserAuthCheck buildUserCheck(List<DLogNettyUserConfig> users) {
    if (CollectionUtils.isEmpty(users)) {
      log.warn(
          "!!! NettyServer config is missing user access restrictions. Any user will be accepted !!!");
      return new UserAuthCheckNoOpImpl();
    }

    return new UserAuthCheckImpl(users);
  }

  private IpWhitelistCheck buildIpWhiteListCheck(Set<String> restrictedToIps) {
    if (CollectionUtils.isEmpty(restrictedToIps)) {
      log.warn("NettyServer config is missing IP Whitelist. Users form any IP will be accepted");
      return new IpWhitelistCheckNoOpImpl();
    }

    return new IpWhitelistCheckImpl(restrictedToIps);
  }
}
