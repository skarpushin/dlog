package org.dlog.webapp.security;

/**
 * Defines WebUI-specific roles which are not present in {@link org.summerb.security.api.Roles}.
 *
 * <p>Each role grants a part of what {@code ROLE_ADMIN} grants in the DLog WebUI, and the roles are
 * independent of each other. {@code ROLE_DLOG_READ} opens the pages which read the stored logs.
 * {@code ROLE_DLOG_CONFIGURE} changes the settings of the WebUI, that is the own code packages and
 * the ingestion credentials, and deletes every stored trace through {@code DELETE /api/traces}. A
 * user who reads and configures needs both roles. Both are meant to be used instead of {@code
 * ROLE_ADMIN} when the authentication provider (e.g. OIDC) allows more granular permissions
 * configuration and a dedicated application role is preferable to the too-wide admin one.
 *
 * <p>The roles are {@link String} constants because {@code @Secured} accepts them as compile-time
 * constants only.
 */
public final class DLogRoles {
  public static final String ROLE_DLOG_READ = "ROLE_DLOG_READ";
  public static final String ROLE_DLOG_CONFIGURE = "ROLE_DLOG_CONFIGURE";

  private DLogRoles() {}
}
