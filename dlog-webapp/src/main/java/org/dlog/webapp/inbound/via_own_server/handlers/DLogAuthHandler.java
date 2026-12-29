package org.dlog.webapp.inbound.via_own_server.handlers;

import com.google.common.base.Preconditions;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.EventExecutorGroup;
import java.time.Duration;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.netty.DLogCredentialsMapper;
import org.dlog.shared.netty.DLogNettyControl;
import org.dlog.shared.netty.DLogNettyControl.Action;
import org.dlog.webapp.inbound.via_own_server.UserAuthCheck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Authenticates a connection with the auth packet which a client sends as its first frame, and
 * rejects a connection which sends anything else. An authenticated connection passes its events on
 * and has its ping messages answered.
 */
public class DLogAuthHandler extends ChannelInboundHandlerAdapter {
  private final Logger log = LoggerFactory.getLogger(getClass());

  public static final int NON_AUTH_PACKETS_COUNT_THRESHOLD = 10;

  /**
   * The trackers below only deduplicate the warn logs and remember the keys which were already
   * reported as offending. They must be bounded (size + expiry), otherwise on a public endpoint
   * every distinct scanner IP or bad-credential "ip-user" combination ever seen is retained for the
   * whole JVM lifetime and memory grows monotonically.
   */
  private static final long MAX_TRACKED_KEYS = 10_000;

  private static final Duration TRACKED_KEY_TTL = Duration.ofHours(1);

  private static final Cache<String, Boolean> NON_AUTH_PACKETS_FOR_IPS = newTrackedKeysCache();
  private static final Cache<String, Boolean> REJECTED_CREDENTIALS_FROM_IPS = newTrackedKeysCache();

  private static Cache<String, Boolean> newTrackedKeysCache() {
    return CacheBuilder.newBuilder()
        .maximumSize(MAX_TRACKED_KEYS)
        .expireAfterWrite(TRACKED_KEY_TTL)
        .build();
  }

  private final UserAuthCheck userAuthCheck;
  private final EventExecutorGroup credentialsCheckExecutor;

  private boolean isAuthenticated = false;
  private boolean isCheckingCredentials = false;
  private int nonAuthPacketsCount = 0;

  public DLogAuthHandler(UserAuthCheck userAuthCheck, EventExecutorGroup credentialsCheckExecutor) {
    Preconditions.checkNotNull(userAuthCheck, "userAuthCheck required");
    Preconditions.checkNotNull(credentialsCheckExecutor, "credentialsCheckExecutor required");
    this.userAuthCheck = userAuthCheck;
    this.credentialsCheckExecutor = credentialsCheckExecutor;
  }

  @Override
  public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
    if (isAuthenticated) {
      if (DLogNettyControl.is((LogEventData) msg, Action.PING)) {
        ctx.writeAndFlush(DLogNettyControl.message(Action.PONG));
        return;
      }
      super.channelRead(ctx, msg);
      return;
    }

    String ip = LogEventDataHandler.getIp(ctx.channel().remoteAddress());
    DLogCredentials credentials = resolveCredentials((LogEventData) msg, ip, ctx);
    if (credentials != null) {
      checkCredentials(ctx, credentials);
    }
  }

  /**
   * Has the credentials checked on the given executor and answers the connection from the event
   * loop of its channel. The check reads the database and verifies a password hash, which takes
   * tens of milliseconds; on the event loop it would hold up every event of every connection which
   * that loop serves. A check which fails is reported to the pipeline as an exception and is not
   * answered at all: a rejection would make the client give up its credentials for good.
   */
  private void checkCredentials(ChannelHandlerContext ctx, DLogCredentials credentials) {
    if (isCheckingCredentials) {
      // The answer to the credentials sent first is on its way
      return;
    }
    isCheckingCredentials = true;
    EventExecutor eventLoop = ctx.executor();
    credentialsCheckExecutor.execute(
        () -> {
          boolean credentialsOk;
          try {
            credentialsOk = userAuthCheck.isCredentialsOk(credentials);
          } catch (RuntimeException e) {
            eventLoop.execute(
                () -> {
                  isCheckingCredentials = false;
                  ctx.fireExceptionCaught(e);
                });
            return;
          }
          eventLoop.execute(() -> credentialsChecked(ctx, credentials, credentialsOk));
        });
  }

  private void credentialsChecked(
      ChannelHandlerContext ctx, DLogCredentials credentials, boolean credentialsOk) {
    isCheckingCredentials = false;
    String ip = LogEventDataHandler.getIp(ctx.channel().remoteAddress());
    String rejectedKey = ip + "-" + credentials.getUser();
    if (!credentialsOk) {
      if (REJECTED_CREDENTIALS_FROM_IPS.asMap().putIfAbsent(rejectedKey, true) == null) {
        log.warn(
            "Invalid username \"{}\" or password came from IP \"{}\"", credentials.getUser(), ip);
      }
      reject(ctx);
      return;
    }

    REJECTED_CREDENTIALS_FROM_IPS.invalidate(rejectedKey);
    isAuthenticated = true;
    ctx.writeAndFlush(DLogNettyControl.message(Action.AUTH_OK));
    log.info(
        "Auth success for ip {} user {} after {} non-auth packets",
        ip,
        credentials.getUser(),
        nonAuthPacketsCount);
  }

  /**
   * Resolves credentials from the given event.
   *
   * @return credentials or null if not resolved
   */
  private DLogCredentials resolveCredentials(
      LogEventData msg, String ip, ChannelHandlerContext ctx) {
    if (!DLogCredentialsMapper.isAuthPacket(msg)) {
      if (NON_AUTH_PACKETS_FOR_IPS.asMap().putIfAbsent(ip, true) == null) {
        log.warn("IP \"{}\" sent a packet which does not contain auth information", ip);
      }

      if (nonAuthPacketsCount++ > NON_AUTH_PACKETS_COUNT_THRESHOLD) {
        reject(ctx);
      }
      return null;
    }

    NON_AUTH_PACKETS_FOR_IPS.invalidate(ip);
    return DLogCredentialsMapper.map(msg);
  }

  private void reject(ChannelHandlerContext ctx) {
    ctx.writeAndFlush(DLogNettyControl.message(Action.AUTH_FAILED))
        .addListener(ChannelFutureListener.CLOSE);
  }
}
