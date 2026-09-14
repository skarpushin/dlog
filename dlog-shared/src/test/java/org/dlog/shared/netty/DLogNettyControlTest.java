package org.dlog.shared.netty;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.dlog.shared.dto.LogEventData;
import org.junit.jupiter.api.Test;

class DLogNettyControlTest {

  @Test
  void createsAndRecognizesControlMessages() {
    LogEventData ping = DLogNettyControl.message(DLogNettyControl.PING);

    assertTrue(DLogNettyControl.is(ping, DLogNettyControl.PING));
    assertFalse(DLogNettyControl.is(ping, DLogNettyControl.PONG));
  }
}
