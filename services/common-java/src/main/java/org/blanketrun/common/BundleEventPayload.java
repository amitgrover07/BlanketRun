package org.blanketrun.common;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * An Inventory domain event. {@code version} is the bundle item's monotonically increasing version;
 * ALLOC projection consumers apply events idempotently and in order (only when stored bundleVersion
 * is lower), per architecture §8.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BundleEventPayload(String type, String bundleId, String orgId, String pointId,
                                 int qtyTotal, int version, String code, String itemsSummary,
                                 String itemTypes) {
  public BundleEventPayload(String type, String bundleId, String orgId, String pointId,
                            int qtyTotal, int version) {
    this(type, bundleId, orgId, pointId, qtyTotal, version, null, null, null);
  }
  public BundleEventPayload(String type, String bundleId, String orgId, String pointId,
                            int qtyTotal, int version, String code, String itemsSummary) {
    this(type, bundleId, orgId, pointId, qtyTotal, version, code, itemsSummary, null);
  }
  public static final String CREATED = "BundleCreated";
  public static final String VOIDED = "BundleVoided";
  public static final String ADJUSTED = "BundleAdjusted";
}
