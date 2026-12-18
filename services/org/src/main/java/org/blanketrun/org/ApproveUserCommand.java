package org.blanketrun.org;
public record ApproveUserCommand(String userId, String orgId, String cityId, String role, int maxClaims) {
  /** Backward-compatible: defaults cityId to the pilot zone. */
  public ApproveUserCommand(String userId, String orgId, String role, int maxClaims) {
    this(userId, orgId, "del", role, maxClaims);
  }
}
