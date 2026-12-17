package org.blanketrun.runs;
import org.blanketrun.common.Av;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import java.util.Map;
public final class RunsKeys {
  private RunsKeys() {}
  private static Map<String,AttributeValue> key(String pk) { return Map.of("PK", Av.s(pk), "SK", Av.s("META")); }
  public static Map<String,AttributeValue> alloc(String bundleId) { return key("ALLOC#" + bundleId); }
  public static Map<String,AttributeValue> pledge(String needId) { return key("PLEDGE#" + needId); }
  public static Map<String,AttributeValue> vol(String userId) { return key("VOL#" + userId); }
  public static Map<String,AttributeValue> run(String runId) { return key("RUN#" + runId); }
}
