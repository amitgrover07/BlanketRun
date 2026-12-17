package org.blanketrun.inventory;
import java.util.List;
public record CreateBundleCommand(String pointId, String pointCode, String orgId, List<BundleLine> lines) {}
