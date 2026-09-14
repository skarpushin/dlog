package org.dlog.webapp.inbound.via_own_server.handlers;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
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

  private static final Set<String> NON_AUTH_PACKETS_FOR_IPS =
      Collections.synchronizedSet(new HashSet<>());
  private static final Set<String> INVALID_AUTH_PACKETS_FROM_IPS =
      Collections.synchronizedSet(new HashSet<>());
  private static final Set<String> NON_WHITELISTED_IPS_FOR_USER =
      Collections.synchronizedSet(new HashSet<>());
  private static final Set<String> NON_WHITELISTED_IPS =
      Collections.synchronizedSet(new HashSet<>());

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
      INVALID_AUTH_PACKETS_FROM_IPS.remove(key);
      return true;
    }

    if (INVALID_AUTH_PACKETS_FROM_IPS.add(key)) {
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
      NON_WHITELISTED_IPS_FOR_USER.remove(key);
      return true;
    }

    if (NON_WHITELISTED_IPS_FOR_USER.add(key)) {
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
      NON_AUTH_PACKETS_FOR_IPS.remove(ip);
      return ret;
    } catch (IllegalArgumentException iae) {
      if (NON_AUTH_PACKETS_FOR_IPS.add(ip)) {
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
      NON_WHITELISTED_IPS.remove(ip);
      return true;
    }

    if (NON_WHITELISTED_IPS.add(ip)) {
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
