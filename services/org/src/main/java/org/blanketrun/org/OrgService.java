package org.blanketrun.org;
import org.blanketrun.common.UserEventPayload;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import static org.blanketrun.common.Av.*;

public class OrgService {
  private final DynamoDbClient ddb;
  private final String table;
  public OrgService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public List<UserEventPayload> approveUser(ApproveUserCommand cmd) {
    String now = Instant.now().toString();
    ddb.putItem(PutItemRequest.builder().tableName(table).item(Map.ofEntries(
        Map.entry("PK", s("USER#" + cmd.userId())), Map.entry("SK", s("META")),
        Map.entry("orgId", s(cmd.orgId())), Map.entry("role", s(cmd.role())),
        Map.entry("status", s("APPROVED")), Map.entry("maxClaims", n(cmd.maxClaims())),
        Map.entry("version", n(1)), Map.entry("updatedAt", s(now)))).build());
    return List.of(new UserEventPayload(UserEventPayload.APPROVED, cmd.userId(), cmd.orgId(), cmd.maxClaims(), 1));
  }

  public String registerPoint(RegisterPointCommand cmd) {
    ddb.putItem(PutItemRequest.builder().tableName(table).item(Map.ofEntries(
        Map.entry("PK", s("POINT#" + cmd.pointId())), Map.entry("SK", s("META")),
        Map.entry("orgId", s(cmd.orgId())), Map.entry("name", s(cmd.name())),
        Map.entry("pointCode", s(cmd.pointCode())), Map.entry("version", n(1)))).build());
    return cmd.pointId();
  }

  public String registerShelter(RegisterShelterCommand cmd) {
    ddb.putItem(PutItemRequest.builder().tableName(table).item(Map.ofEntries(
        Map.entry("PK", s("SHELTER#" + cmd.shelterId())), Map.entry("SK", s("META")),
        Map.entry("orgId", s(cmd.orgId())), Map.entry("name", s(cmd.name())),
        Map.entry("type", s(cmd.type())), Map.entry("addressVisibility", s("CLAIM_ONLY")),
        Map.entry("version", n(1)))).build());
    return cmd.shelterId();
  }
}
