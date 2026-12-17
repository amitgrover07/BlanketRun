package org.blanketrun.org;
import org.blanketrun.common.Av;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import java.util.Map;
public final class OrgKeys {
  private OrgKeys() {}
  private static Map<String,AttributeValue> key(String pk) { return Map.of("PK", Av.s(pk), "SK", Av.s("META")); }
  public static Map<String,AttributeValue> user(String userId) { return key("USER#" + userId); }
  public static Map<String,AttributeValue> point(String pointId) { return key("POINT#" + pointId); }
  public static Map<String,AttributeValue> shelter(String shelterId) { return key("SHELTER#" + shelterId); }
}
