package org.dlog.client.appender.sender.netty;

import java.util.Timer;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.io.LogEventDataIoGsonImpl;
import org.junit.jupiter.api.Disabled;

@Disabled
public class LogEventSenderNettyImplDevUtil {

  // @Test // commented out because Junie somehow ignores `@Disabled` annotation and still runs this
  // test which makes whole junie plan to get stuck
  public void testConnection() throws InterruptedException {
    LogEventSenderNettyImpl client =
        new LogEventSenderNettyImpl("localhost", 9001, new LogEventDataIoGsonImpl(), new Timer());

    LogEventData authPacket = new LogEventData();
    authPacket.setUser("user");
    authPacket.setTraceId("password");

    client.connectAsync(authPacket);

    while (!client.isCanSend()) {
      Thread.sleep(50);
    }

    LogEventData data = new LogEventData();
    data.setTraceId("123");
    data.setUser("user123");
    client.send(data);

    Thread.sleep(1000000000);

    // client.blockUntilDisconnected();
  }
}
