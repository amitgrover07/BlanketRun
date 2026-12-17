package org.blanketrun.inventory;
public record AdjustBundleCommand(String pointId, String bundleId, int newQtyTotal, int expectedVersion) {}
