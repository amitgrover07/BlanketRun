package org.blanketrun.common;
/**
 * An Inventory domain event. {@code version} is the bundle item's monotonically increasing version;
 * ALLOC projection consumers apply events idempotently and in order (only when stored bundleVersion
 * is lower), per architecture §8.
 */
public record BundleEventPayload(String type, String bundleId, String orgId, String pointId,
                                 int qtyTotal, int version) {
  public static final String CREATED = "BundleCreated";
  public static final String VOIDED = "BundleVoided";
  public static final String ADJUSTED = "BundleAdjusted";
}
