package org.blanketrun.org;
public record RegisterShelterCommand(String shelterId, String orgId, String cityId, String name, String type) {
  /** Backward-compatible: defaults cityId to the pilot zone. */
  public RegisterShelterCommand(String shelterId, String orgId, String name, String type) {
    this(shelterId, orgId, "del", name, type);
  }
}
