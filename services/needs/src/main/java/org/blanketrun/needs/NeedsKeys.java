package org.blanketrun.needs;
import org.blanketrun.common.Av;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import java.util.Map;
public final class NeedsKeys {
  private NeedsKeys() {}
  public static Map<String,AttributeValue> need(String shelterId, String needId) {
    return Map.of("PK", Av.s("SHELTER#" + shelterId), "SK", Av.s("NEED#" + needId));
  }
  /** Local copy of the shelter registry (projected from Org's ShelterRegistered). */
  public static Map<String,AttributeValue> shelter(String shelterId) {
    return Map.of("PK", Av.s("SHELTER#" + shelterId), "SK", Av.s("META"));
  }
}
