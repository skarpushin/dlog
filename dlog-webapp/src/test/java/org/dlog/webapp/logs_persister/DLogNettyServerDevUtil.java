package org.dlog.webapp.logs_persister;

import org.dlog.shared.io.LogEventDataIoGsonImpl;
import org.dlog.webapp.inbound.via_own_server.DLogNettyServer;
import org.dlog.webapp.inbound.via_own_server.IpWhitelistCheckNoOpImpl;
import org.dlog.webapp.inbound.via_own_server.UserAuthCheckNoOpImpl;
import org.dlog.webapp.inbound.via_own_server.handlers.ShardedPersistDispatcher;
import org.dlog.webapp.inbound.via_own_server.impl.DLogNettyServerConfigLoaderFileImpl;
import org.dlog.webapp.inbound.via_own_server.impl.DLogNettyServerImpl;
import org.junit.jupiter.api.Disabled;
import org.mockito.Mockito;

@Disabled
public class DLogNettyServerDevUtil {

  // @Test // commented out because Junie somehow ignores `@Disabled` annotation and still runs this
  // test which makes whole junie plan to get stuck
  public void testServerCanBeStarted() throws InterruptedException {
    DLogNettyServer server =
        new DLogNettyServerImpl(
            DLogNettyServerConfigLoaderFileImpl.buildDefaultConfig().getServerBindingConfig(),
            new LogEventDataIoGsonImpl(),
            new IpWhitelistCheckNoOpImpl(),
            new UserAuthCheckNoOpImpl(),
            new ShardedPersistDispatcher(Mockito.mock(LogsPersistService.class)));
    server.start();
    server.blockThreadUntilServerStopped();
  }
}
