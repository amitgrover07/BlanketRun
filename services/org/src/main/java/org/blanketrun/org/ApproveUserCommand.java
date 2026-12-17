package org.blanketrun.org;
public record ApproveUserCommand(String userId, String orgId, String role, int maxClaims) {}
