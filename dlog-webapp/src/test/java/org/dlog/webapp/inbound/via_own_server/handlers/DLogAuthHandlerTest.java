package org.dlog.webapp.inbound.via_own_server.handlers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.DefaultEventExecutorGroup;
import io.netty.util.concurrent.EventExecutorGroup;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.netty.DLogCredentialsMapper;
import org.dlog.shared.netty.DLogNettyControl;
import org.dlog.shared.netty.DLogNettyControl.Action;
import org.dlog.webapp.inbound.via_own_server.UserAuthCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Verifies how a connection is authenticated, against a check which knows one pair of credentials.
 * How a pair is verified against the stored credentials is covered by {@code
 * IngestionCredentialsIntegrationTest}.
 */
class DLogAuthHandlerTest {

  private static final String USERNAME = "client";
  private static final String PASSWORD = "secret";

  private static final int CLIENT_PORT = 40000;

  private EventExecutorGroup credentialsCheckExecutor;

  @BeforeEach
  void startCheckExecutor() {
    credentialsCheckExecutor = new DefaultEventExecutorGroup(1);
  }

  @AfterEach
  void stopCheckExecutor() throws InterruptedException {
    credentialsCheckExecutor.shutdownGracefully(0, 0, TimeUnit.SECONDS).sync();
  }

  @Test
  void correctCredentialsAuthenticateTheConnectionAndItsEventsFollow() throws Exception {
    // GIVEN: a connection
    EmbeddedChannel channel = newConnection(acceptingOnly());

    // WHEN: its auth packet carries the correct credentials
    channel.writeInbound(authPacket(USERNAME, PASSWORD));

    // THEN: the connection is accepted and stays open
    assertControlMessage(channel, Action.AUTH_OK);
    assertTrue(channel.isOpen());

    // AND: its events follow, and its ping is answered
    LogEventData event = new LogEventData();
    channel.writeInbound(event);
    assertSame(event, channel.readInbound());
    channel.writeInbound(DLogNettyControl.message(Action.PING));
    assertControlMessage(channel, Action.PONG);
    channel.finishAndReleaseAll();
  }

  @ParameterizedTest
  @ValueSource(strings = {"wrong", ""})
  void wrongPasswordIsRejectedAndTheConnectionIsClosed(String wrongPassword) throws Exception {
    // GIVEN: a connection
    EmbeddedChannel channel = newConnection(acceptingOnly());

    // WHEN: its auth packet carries a wrong password
    channel.writeInbound(authPacket(USERNAME, wrongPassword));

    // THEN: the connection is rejected and closed
    assertControlMessage(channel, Action.AUTH_FAILED);
    assertFalse(channel.isOpen());
    channel.finishAndReleaseAll();
  }

  @Test
  void unknownUsernameIsRejectedAndTheConnectionIsClosed() throws Exception {
    // GIVEN: a connection
    EmbeddedChannel channel = newConnection(acceptingOnly());

    // WHEN: its auth packet names a user which does not exist
    channel.writeInbound(authPacket("nobody", PASSWORD));

    // THEN: the connection is rejected and closed
    assertControlMessage(channel, Action.AUTH_FAILED);
    assertFalse(channel.isOpen());
    channel.finishAndReleaseAll();
  }

  @Test
  void packetsWithoutCredentialsAreRejectedAfterTheThreshold() throws Exception {
    // GIVEN: a connection
    EmbeddedChannel channel = newConnection(acceptingOnly());

    // WHEN: more packets without credentials arrive than the threshold allows
    int toleratedPackets = DLogAuthHandler.NON_AUTH_PACKETS_COUNT_THRESHOLD + 1;
    for (int i = 0; i < toleratedPackets; i++) {
      channel.writeInbound(new LogEventData());
    }
    assertNull(channel.readOutbound());
    assertTrue(channel.isOpen());
    channel.writeInbound(new LogEventData());

    // THEN: the connection is rejected and closed
    assertControlMessage(channel, Action.AUTH_FAILED);
    assertFalse(channel.isOpen());
    channel.finishAndReleaseAll();
  }

  @Test
  void aFailingCheckIsReportedToThePipelineAndLeavesTheConnectionUnanswered() throws Exception {
    // GIVEN: a connection whose credentials cannot be verified
    List<Throwable> reported = new ArrayList<>();
    UserAuthCheck failing =
        credentials -> {
          throw new IllegalStateException("database is down");
        };
    EmbeddedChannel channel = newConnection(failing, new ExceptionCollector(reported));

    // WHEN: its auth packet arrives
    channel.writeInbound(authPacket(USERNAME, PASSWORD));

    // THEN: the failure reaches the next handler, and the connection gets no answer: a rejection
    // would make the client give its credentials up for good
    awaitReported(reported, channel, 1);
    assertEquals("database is down", reported.get(0).getMessage());
    assertNull(channel.readOutbound());
    assertTrue(channel.isOpen());

    // AND: a later auth packet of the connection is checked again
    channel.writeInbound(authPacket(USERNAME, PASSWORD));
    awaitReported(reported, channel, 2);
    channel.finishAndReleaseAll();
  }

  /**
   * A connection as the server sees it: authenticated by a handler which uses the given check and
   * followed by the given handlers.
   */
  private EmbeddedChannel newConnection(
      UserAuthCheck userAuthCheck, ChannelHandler... nextHandlers) {
    ChannelHandler[] handlers = new ChannelHandler[nextHandlers.length + 1];
    handlers[0] = new DLogAuthHandler(userAuthCheck, credentialsCheckExecutor);
    System.arraycopy(nextHandlers, 0, handlers, 1, nextHandlers.length);
    return new ClientConnection(handlers);
  }

  /** Accepts only the credentials of this test. */
  private static UserAuthCheck acceptingOnly() {
    return credentials ->
        USERNAME.equals(credentials.getUser()) && PASSWORD.equals(credentials.getPassword());
  }

  private static LogEventData authPacket(String username, String password) {
    return DLogCredentialsMapper.map(new DLogCredentials(username, password));
  }

  private static void assertControlMessage(EmbeddedChannel channel, Action action)
      throws InterruptedException {
    assertTrue(DLogNettyControl.is(awaitOutbound(channel), action), "Expected " + action);
  }

  /**
   * Returns the next message which the handler wrote. The check runs on another thread, so the
   * event loop of the channel must be let run what it queued.
   */
  private static LogEventData awaitOutbound(EmbeddedChannel channel) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (System.nanoTime() < deadline) {
      channel.runPendingTasks();
      LogEventData written = channel.readOutbound();
      if (written != null) {
        return written;
      }
      TimeUnit.MILLISECONDS.sleep(5);
    }
    throw new AssertionError("The handler wrote nothing to the channel");
  }

  /** Lets the event loop of the channel run until the given number of exceptions is collected. */
  private static void awaitReported(
      List<Throwable> reported, EmbeddedChannel channel, int expectedSize)
      throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (System.nanoTime() < deadline) {
      channel.runPendingTasks();
      if (reported.size() >= expectedSize) {
        return;
      }
      TimeUnit.MILLISECONDS.sleep(5);
    }
    throw new AssertionError(
        expectedSize
            + " exceptions were expected at the next handler, "
            + reported.size()
            + " arrived");
  }

  /** Collects the exceptions which reach the end of the pipeline. */
  private static final class ExceptionCollector extends ChannelInboundHandlerAdapter {
    private final List<Throwable> reported;

    ExceptionCollector(List<Throwable> reported) {
      this.reported = reported;
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
      reported.add(cause);
    }
  }

  /** A connection of a client, which has a remote address as a server socket connection has. */
  private static final class ClientConnection extends EmbeddedChannel {
    private static final SocketAddress CLIENT_ADDRESS =
        new InetSocketAddress("10.0.0.1", CLIENT_PORT);

    ClientConnection(ChannelHandler... handlers) {
      super(handlers);
    }

    @Override
    public SocketAddress remoteAddress() {
      return CLIENT_ADDRESS;
    }
  }
}
