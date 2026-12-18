package org.blanketrun.inventory;
import java.util.List;
public record CreateBundleCommand(String pointId, String pointCode, String orgId, String cityId, List<BundleLine> lines) {
  /** Backward-compatible: defaults cityId to the pilot zone. */
  public CreateBundleCommand(String pointId, String pointCode, String orgId, List<BundleLine> lines) {
    this(pointId, pointCode, orgId, "del", lines);
  }
}
