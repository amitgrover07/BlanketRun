package org.blanketrun.runs;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.EventJson;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.*;

/** Run lifecycle: PICKED_UP -> DELIVERED (US-35). Completes the run: bundle DONE, volunteer freed.
 *  The shelter's need receipt (PLEDGE received) is applied via the shelter's confirmReceipt /
 *  the RunDelivered event — not here (service boundary). Owner-authorized. */
public class DeliveryService {
  private final DynamoDbClient ddb;
  private final String table;
  public DeliveryService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public void deliver(String actorId, String runId) {
    var run = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.run(runId)).consistentRead(true).build()).item();
    if (run == null || run.isEmpty()) throw new ApiError(404, "RUN_NOT_FOUND", "Run not found");
    if (!run.get("volunteerId").s().equals(actorId)) throw new ApiError(403, "FORBIDDEN", "Not your run");
    String bundleId = run.get("bundleId").s();
    String needId = run.get("needId").s();
    String volId = run.get("volunteerId").s();
    var pledge = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.pledge(needId)).consistentRead(true).build()).item();
    if (pledge != null && !pledge.isEmpty() && pledge.get("status") != null
        && "CANCELLED".equals(pledge.get("status").s())) {
      throw new ApiError(409, "NEED_CANCELLED",
          "Target need was cancelled mid-route; redirect this run to an open shelter need instead");
    }
    String data = EventJson.data(Map.of("runId", runId, "bundleId", bundleId, "needId", needId));

    var tx = TransactWriteItemsRequest.builder().transactItems(
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.run(runId))
        .updateExpression("SET #st = :done, GSI2SK = :done, version = version + :one, updatedAt = :now, "
            + "lastEvent = :le, lastEventData = :led")
        .conditionExpression("#st IN (:picked, :redirected)")   // PRD §14.2: PICKED_UP or REDIRECTED -> DELIVERED
        .expressionAttributeNames(Map.of("#st", "state"))
        .expressionAttributeValues(Map.of(":done", s("DELIVERED"), ":picked", s("PICKED_UP"),
            ":redirected", s("REDIRECTED"), ":one", n(1),
            ":now", s(java.time.Instant.now().toString()), ":le", s("RunDelivered"), ":led", s(data)))
        .build()).build(),
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.alloc(bundleId))
        .updateExpression("SET #s = :done")
        .conditionExpression("#s = :claimed")
        .expressionAttributeNames(Map.of("#s", "status"))
        .expressionAttributeValues(Map.of(":done", s("DONE"), ":claimed", s("CLAIMED")))
        .build()).build(),
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.vol(volId))
        .updateExpression("SET activeClaims = activeClaims - :one")
        .conditionExpression("activeClaims >= :one")   // never drive activeClaims negative
        .expressionAttributeValues(Map.of(":one", n(1)))
        .build()).build()
    ).build();

    try { ddb.transactWriteItems(tx); }
    catch (TransactionCanceledException e) { throw new ApiError(409, "NOT_DELIVERABLE", "Run is not in PICKED_UP or REDIRECTED state"); }
  }
}
