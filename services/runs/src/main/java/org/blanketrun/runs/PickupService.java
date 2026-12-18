package org.blanketrun.runs;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.EventJson;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.*;

/** Run lifecycle: CLAIMED -> PICKED_UP (US-34). Lead/volunteer confirm handover. */
public class PickupService {
  private final DynamoDbClient ddb;
  private final String table;
  public PickupService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  /**
   * CLAIMED -> PICKED_UP. The actor (LEAD or the volunteer) must be in the run's org (tenant
   * isolation). Pickup-CODE verification against pickupCodeHash is deferred until the code-delivery
   * path exists (ClaimService hashes the code and does not yet surface the plaintext to anyone).
   */
  public void pickup(String actorOrgId, String runId) {
    String data = EventJson.data(Map.of("runId", runId));
    try {
      ddb.updateItem(UpdateItemRequest.builder().tableName(table)
          .key(RunsKeys.run(runId))
          .updateExpression("SET #st = :picked, GSI2SK = :picked, version = version + :one, "
              + "lastEvent = :le, lastEventData = :led")
          .conditionExpression("#st = :claimed AND orgId = :org")
          .expressionAttributeNames(Map.of("#st", "state"))
          .expressionAttributeValues(Map.of(":picked", s("PICKED_UP"), ":claimed", s("CLAIMED"),
              ":org", s(actorOrgId), ":one", n(1), ":le", s("RunPickedUp"), ":led", s(data)))
          .build());
    } catch (ConditionalCheckFailedException e) {
      throw new ApiError(409, "NOT_CLAIMED", "Run is not in CLAIMED state or wrong organisation");
    }
  }
}
