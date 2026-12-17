package org.blanketrun.org;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.UserEventPayload;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import static org.blanketrun.common.Av.*;

public class OrgService {
  private final DynamoDbClient ddb;
  private final String table;
  public OrgService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public List<UserEventPayload> approveUser(ApproveUserCommand cmd) {
    String now = Instant.now().toString();
    putNew("USER#" + cmd.userId(), Map.ofEntries(
        Map.entry("orgId", s(cmd.orgId())), Map.entry("role", s(cmd.role())),
        Map.entry("status", s("APPROVED")), Map.entry("maxClaims", n(cmd.maxClaims())),
        Map.entry("version", n(1)), Map.entry("updatedAt", s(now))), "USER_EXISTS");
    return List.of(new UserEventPayload(UserEventPayload.APPROVED, cmd.userId(), cmd.orgId(), cmd.maxClaims(), 1));
  }

  public String registerPoint(RegisterPointCommand cmd) {
    putNew("POINT#" + cmd.pointId(), Map.ofEntries(
        Map.entry("orgId", s(cmd.orgId())), Map.entry("name", s(cmd.name())),
        Map.entry("pointCode", s(cmd.pointCode())), Map.entry("version", n(1))), "POINT_EXISTS");
    return cmd.pointId();
  }

  public String registerShelter(RegisterShelterCommand cmd) {
    putNew("SHELTER#" + cmd.shelterId(), Map.ofEntries(
        Map.entry("orgId", s(cmd.orgId())), Map.entry("name", s(cmd.name())),
        Map.entry("type", s(cmd.type())), Map.entry("addressVisibility", s("CLAIM_ONLY")),
        Map.entry("version", n(1))), "SHELTER_EXISTS");
    return cmd.shelterId();
  }

  /**
   * Create-only write: rejects overwrites of an existing item (prevents cross-tenant hijack of a
   * registry entry). Re-approval / re-registration is a separate UPDATE operation (deferred) that
   * must read-check the current orgId and bump version.
   */
  private void putNew(String pk, Map<String, AttributeValue> attrs, String existsCode) {
    var item = new java.util.HashMap<String, AttributeValue>(attrs);
    item.put("PK", s(pk));
    item.put("SK", s("META"));
    try {
      ddb.putItem(PutItemRequest.builder().tableName(table).item(item)
          .conditionExpression("attribute_not_exists(PK)").build());
    } catch (ConditionalCheckFailedException e) {
      throw new ApiError(409, existsCode, "Already exists; use an update operation");
    }
  }
}
