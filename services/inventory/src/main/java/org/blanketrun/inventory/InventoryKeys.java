package org.blanketrun.inventory;
import org.blanketrun.common.Av;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import java.util.Map;
public final class InventoryKeys {
  private InventoryKeys() {}
  public static Map<String,AttributeValue> bundle(String pointId, String bundleId) {
    return Map.of("PK", Av.s("POINT#" + pointId), "SK", Av.s("BUNDLE#" + bundleId));
  }
  public static String pointPk(String pointId) { return "POINT#" + pointId; }
  /** Local copy of the point registry (projected from Org's CollectionPointRegistered). */
  public static Map<String,AttributeValue> point(String pointId) {
    return Map.of("PK", Av.s("POINT#" + pointId), "SK", Av.s("META"));
  }
}
