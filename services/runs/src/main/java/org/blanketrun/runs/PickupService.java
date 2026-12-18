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

  public void pickup(String runId) {
    String data = EventJson.data(Map.of("runId", runId));
    try {
      ddb.updateItem(UpdateItemRequest.builder().tableName(table)
          .key(RunsKeys.run(runId))
          .updateExpression("SET #st = :picked, GSI2SK = :picked, version = version + :one, "
              + "lastEvent = :le, lastEventData = :led")
          .conditionExpression("#st = :claimed")
          .expressionAttributeNames(Map.of("#st", "state"))
          .expressionAttributeValues(Map.of(":picked", s("PICKED_UP"), ":claimed", s("CLAIMED"),
              ":one", n(1), ":le", s("RunPickedUp"), ":led", s(data)))
          .build());
    } catch (ConditionalCheckFailedException e) {
      throw new ApiError(409, "NOT_CLAIMED", "Run is not in CLAIMED state");
    }
  }
}
