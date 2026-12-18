package org.blanketrun.runs;
public record ClaimCommand(String bundleId, String needId, String volunteerId, String orgId,
                           String cityId, int qtyMin) {
  /** Backward-compatible: defaults cityId to the pilot zone. */
  public ClaimCommand(String bundleId, String needId, String volunteerId, String orgId, int qtyMin) {
    this(bundleId, needId, volunteerId, orgId, "del", qtyMin);
  }
}
