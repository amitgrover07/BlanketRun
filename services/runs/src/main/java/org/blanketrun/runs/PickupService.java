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
  public void pickup(String actorId, String actorOrgId, boolean isLead, String runId) {
    String data = EventJson.data(Map.of("runId", runId));
    var values = new java.util.HashMap<String, software.amazon.awssdk.services.dynamodb.model.AttributeValue>(Map.of(
        ":picked", s("PICKED_UP"), ":claimed", s("CLAIMED"), ":org", s(actorOrgId),
        ":one", n(1), ":now", s(java.time.Instant.now().toString()), ":le", s("RunPickedUp"), ":led", s(data)));
    // A LEAD can confirm pickup for any run in their org; a volunteer only for their own run.
    String cond = "#st = :claimed AND orgId = :org";
    if (!isLead) { cond += " AND volunteerId = :actor"; values.put(":actor", s(actorId)); }
    try {
      ddb.updateItem(UpdateItemRequest.builder().tableName(table)
          .key(RunsKeys.run(runId))
          .updateExpression("SET #st = :picked, GSI2SK = :picked, version = version + :one, "
              + "updatedAt = :now, lastEvent = :le, lastEventData = :led")
          .conditionExpression(cond)
          .expressionAttributeNames(Map.of("#st", "state"))
          .expressionAttributeValues(values)
          .build());
    } catch (ConditionalCheckFailedException e) {
      throw new ApiError(409, "NOT_CLAIMED", "Run not claimable by this actor (state/org/owner mismatch)");
    }
  }
}
