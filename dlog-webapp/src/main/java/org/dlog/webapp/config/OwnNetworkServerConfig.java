package org.dlog.webapp.config;

import org.dlog.shared.io.LogEventDataIoGsonImpl;
import org.dlog.webapp.db.dao.IngestionCredentialRowService;
import org.dlog.webapp.inbound.via_own_server.DLogNettyServer;
import org.dlog.webapp.inbound.via_own_server.UserAuthCheck;
import org.dlog.webapp.inbound.via_own_server.handlers.PersistDispatcher;
import org.dlog.webapp.inbound.via_own_server.impl.DLogNettyServerImpl;
import org.dlog.webapp.inbound.via_own_server.impl.UserAuthCheckImpl;
import org.dlog.webapp.security.PasswordHasher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Provides the server which receives log events from DLog clients over its own TCP port. */
@Configuration
public class OwnNetworkServerConfig {

  @Bean
  UserAuthCheck userAuthCheck(
      IngestionCredentialRowService ingestionCredentialRowService, PasswordHasher passwordHasher) {
    return new UserAuthCheckImpl(ingestionCredentialRowService, passwordHasher);
  }

  @Bean
  DLogNettyServer nettyServer(
      @Value("${netty.server.port}") int port,
      UserAuthCheck userAuthCheck,
      PersistDispatcher persistDispatcher) {

    DLogNettyServer server =
        new DLogNettyServerImpl(
            port, new LogEventDataIoGsonImpl(), userAuthCheck, persistDispatcher);
    server.start();
    return server;
  }
}
