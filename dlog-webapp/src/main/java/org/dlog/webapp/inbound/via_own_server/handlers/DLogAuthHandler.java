package org.dlog.webapp.inbound.via_own_server.handlers;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.time.Duration;
import org.dlog.shared.dto.DLogCredentials;
import org.dlog.shared.dto.LogEventData;
import org.dlog.shared.netty.DLogCredentialsMapper;
import org.dlog.shared.netty.DLogNettyControl;
import org.dlog.webapp.inbound.via_own_server.IpWhitelistCheck;
import org.dlog.webapp.inbound.via_own_server.UserAuthCheck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class DLogAuthHandler extends ChannelInboundHandlerAdapter {
  private final Logger log = LoggerFactory.getLogger(getClass());

  public static final int NON_AUTH_PACKETS_COUNT_THRESHOLD = 10;

  /**
   * The trackers below only deduplicate the warn logs: they remember the keys which were already
   * reported as offending. They must be bounded (size + expiry), otherwise on a public endpoint
   * every distinct scanner IP or bad-credential "ip-user" combination ever seen is retained for the
   * whole JVM lifetime and memory grows monotonically.
   */
  private static final long MAX_TRACKED_KEYS = 10_000;

  private static final Duration TRACKED_KEY_TTL = Duration.ofHours(1);

  private static final Cache<String, Boolean> NON_AUTH_PACKETS_FOR_IPS = newTrackedKeysCache();
  private static final Cache<String, Boolean> INVALID_AUTH_PACKETS_FROM_IPS = newTrackedKeysCache();
  private static final Cache<String, Boolean> NON_WHITELISTED_IPS_FOR_USER = newTrackedKeysCache();
  private static final Cache<String, Boolean> NON_WHITELISTED_IPS = newTrackedKeysCache();

  private static Cache<String, Boolean> newTrackedKeysCache() {
    return CacheBuilder.newBuilder()
        .maximumSize(MAX_TRACKED_KEYS)
        .expireAfterWrite(TRACKED_KEY_TTL)
        .build();
  }

  private final IpWhitelistCheck ipWhitelistCheck;
  private final UserAuthCheck userAuthCheck;

  private boolean isAuthenticated = false;
  private int nonAuthPacketsCount = 0;

  public DLogAuthHandler(IpWhitelistCheck ipWhitelistCheck, UserAuthCheck userAuthCheck) {
    this.ipWhitelistCheck = ipWhitelistCheck;
    this.userAuthCheck = userAuthCheck;
  }

  @Override
  public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
    if (isAuthenticated) {
      if (DLogNettyControl.is((LogEventData) msg, DLogNettyControl.PING)) {
        ctx.writeAndFlush(DLogNettyControl.message(DLogNettyControl.PONG));
        return;
      }
      super.channelRead(ctx, msg);
      return;
    }

    String ip = LogEventDataHandler.getIp(ctx.channel().remoteAddress());
    if (!performIpWhitelistCheck(ctx, ip)) {
      return;
    }

    DLogCredentials credentials = resolveCredentials((LogEventData) msg, ip, ctx);
    if (credentials == null) {
      return;
    }

    if (!performUserIpCheck(ip, credentials.getUser(), ctx)) {
      return;
    }

    if (!performUserCredentialsCheck(ctx, credentials, ip)) {
      return;
    }

    // if we're here, it means that auth fully succeeded
    isAuthenticated = true;
    ctx.writeAndFlush(DLogNettyControl.message(DLogNettyControl.AUTH_OK));
    log.info(
        "Auth success for ip {} user {} after {} non-auth packets",
        ip,
        credentials.getUser(),
        nonAuthPacketsCount);
  }

  private boolean performUserCredentialsCheck(
      ChannelHandlerContext ctx, DLogCredentials credentials, String ip) {
    String key = ip + "-" + credentials.getUser();
    if (userAuthCheck.isCredentialsOk(credentials)) {
      INVALID_AUTH_PACKETS_FROM_IPS.invalidate(key);
      return true;
    }

    if (INVALID_AUTH_PACKETS_FROM_IPS.asMap().putIfAbsent(key, Boolean.TRUE) == null) {
      log.warn(
          "Invalid User Name \"{}\" or Password \"{}\" came from IP \"{}\"",
          credentials.getUser(),
          credentials.getPassword(),
          ip);
    }

    reject(ctx);
    return false;
  }

  private boolean performUserIpCheck(String ip, String user, ChannelHandlerContext ctx) {
    String key = ip + "-" + user;
    if (userAuthCheck.isIpWhitelistedForUser(ip, user)) {
      NON_WHITELISTED_IPS_FOR_USER.invalidate(key);
      return true;
    }

    if (NON_WHITELISTED_IPS_FOR_USER.asMap().putIfAbsent(key, Boolean.TRUE) == null) {
      log.warn("IP \"{}\" is not whitelisted for User \"{}\"", ip, user);
    }
    reject(ctx);
    return false;
  }

  /**
   * Just to keep it simple, we do not introduce complexity into the protocol. We just reuse
   * existing data structure to transmit credentials info
   *
   * @return credentials or null if not resolved
   */
  private DLogCredentials resolveCredentials(
      LogEventData msg, String ip, ChannelHandlerContext ctx) {
    try {
      DLogCredentials ret = DLogCredentialsMapper.map(msg);
      NON_AUTH_PACKETS_FOR_IPS.invalidate(ip);
      return ret;
    } catch (IllegalArgumentException iae) {
      if (NON_AUTH_PACKETS_FOR_IPS.asMap().putIfAbsent(ip, Boolean.TRUE) == null) {
        log.warn("IP \"{}\" sent a packet which does not contain auth information", ip);
      }

      if (nonAuthPacketsCount++ > NON_AUTH_PACKETS_COUNT_THRESHOLD) {
        reject(ctx);
      }
      return null;
    }
  }

  private boolean performIpWhitelistCheck(ChannelHandlerContext ctx, String ip) {
    if (ipWhitelistCheck.isWhitelisted(ip)) {
      NON_WHITELISTED_IPS.invalidate(ip);
      return true;
    }

    if (NON_WHITELISTED_IPS.asMap().putIfAbsent(ip, Boolean.TRUE) == null) {
      log.warn("IP whitelist verification failed for {}", ip);
    }
    reject(ctx);
    return false;
  }

  private void reject(ChannelHandlerContext ctx) {
    ctx.writeAndFlush(DLogNettyControl.message(DLogNettyControl.AUTH_FAILED))
        .addListener(ChannelFutureListener.CLOSE);
  }
}
