package org.blanketrun.common;
/** An Org/Identity domain event. {@code version} is the user item's version (idempotent VOL projection). */
public record UserEventPayload(String type, String userId, String orgId, int maxClaims, int version) {
  public static final String APPROVED = "UserApproved";
}
