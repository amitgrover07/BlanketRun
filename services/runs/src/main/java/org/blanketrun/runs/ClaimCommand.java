package org.blanketrun.runs;
public record ClaimCommand(String bundleId, String needId, String volunteerId, String orgId, int qtyMin) {}
