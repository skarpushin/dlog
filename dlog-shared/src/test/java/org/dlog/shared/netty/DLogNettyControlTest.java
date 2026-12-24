package org.dlog.shared.netty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.dlog.shared.dto.LogEventData;
import org.junit.jupiter.api.Test;

class DLogNettyControlTest {

  @Test
  void createsAndRecognizesControlMessages() {
    // Given
    LogEventData ping = DLogNettyControl.message(DLogNettyControl.Action.PING);

    // Then
    assertTrue(DLogNettyControl.is(ping, DLogNettyControl.Action.PING));
    assertFalse(DLogNettyControl.is(ping, DLogNettyControl.Action.PONG));
    assertFalse(DLogNettyControl.is(null, DLogNettyControl.Action.PING));
  }

  @Test
  void wireValuesStayWhatTheProtocolDefines() {
    // Clients and servers of any version understand each other by exactly these values
    assertEquals("__dlog_auth_ok", DLogNettyControl.Action.AUTH_OK.getWireValue());
    assertEquals("__dlog_auth_failed", DLogNettyControl.Action.AUTH_FAILED.getWireValue());
    assertEquals("__dlog_ping", DLogNettyControl.Action.PING.getWireValue());
    assertEquals("__dlog_pong", DLogNettyControl.Action.PONG.getWireValue());
  }
}
