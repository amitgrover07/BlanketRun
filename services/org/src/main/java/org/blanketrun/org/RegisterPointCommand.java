package org.blanketrun.org;
public record RegisterPointCommand(String pointId, String orgId, String cityId, String name, String pointCode) {
  /** Backward-compatible: defaults cityId to the pilot zone. */
  public RegisterPointCommand(String pointId, String orgId, String name, String pointCode) {
    this(pointId, orgId, "del", name, pointCode);
  }
}
