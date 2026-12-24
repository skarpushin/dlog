package org.dlog.webapp.security;

/**
 * Defines WebUI-specific roles which are not present in {@link org.summerb.security.api.Roles}.
 *
 * <p>{@code ROLE_DLOG} grants the same access to the DLog WebUI as {@code ROLE_ADMIN}, but is meant
 * to be used instead of it when the authentication provider (e.g. OIDC) allows more granular
 * permissions configuration and a dedicated application role is preferable to the too-wide admin
 * one.
 */
public final class DLogRoles {
  public static final String ROLE_DLOG = "ROLE_DLOG";

  private DLogRoles() {}
}
