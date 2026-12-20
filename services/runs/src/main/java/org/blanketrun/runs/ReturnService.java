package org.blanketrun.runs;

import org.blanketrun.common.ApiError;
import org.blanketrun.common.EventJson;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.util.ArrayList;
import java.util.Map;

import static org.blanketrun.common.Av.*;

/**
 * Run lifecycle: PICKED_UP / REDIRECTED -> RETURNED.
 *
 * When a volunteer cannot complete a picked-up delivery (for example, the target shelter
 * cancelled mid-route and no eligible open need needs the items), the volunteer physically brings
 * the bundle back to the collection point and the LEAD confirms receipt back at the point:
 *   - RUN# transitions PICKED_UP/REDIRECTED -> RETURNED (terminal)
 *   - ALLOC# flips back to AVAILABLE and restores sparse GSI3 keys (reappears on the board)
 *   - PLEDGE# releases the run's qty safely via PledgeRelease CAS (never negative)
 *   - VOL# decrements activeClaims (frees the volunteer's claim slot)
 */
public class ReturnService {
  private final DynamoDbClient ddb;
  private final String table;

  public ReturnService(DynamoDbClient ddb, String table) {
    this.ddb = ddb;
    this.table = table;
  }

  public void returnToPoint(String actorOrgId, String runId) {
    var run = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.run(runId)).consistentRead(true).build()).item();
    if (run == null || run.isEmpty()) throw new ApiError(404, "RUN_NOT_FOUND", "Run not found");

    String orgId = run.get("orgId").s();
    if (!orgId.equals(actorOrgId)) throw new ApiError(403, "FORBIDDEN", "Different organisation");

    String state = run.get("state").s();
    if (!"PICKED_UP".equals(state) && !"REDIRECTED".equals(state)) {
      throw new ApiError(409, "NOT_RETURNABLE", "Only PICKED_UP or REDIRECTED runs can be returned to point");
    }

    String bundleId = run.get("bundleId").s();
    String needId = run.get("needId").s();
    String volId = run.get("volunteerId").s();
    int qty = Integer.parseInt(run.get("qty").n());
    String data = EventJson.data(Map.of(
        "type", "RunReturned", "runId", runId, "bundleId", bundleId,
        "needId", needId, "volunteerId", volId, "orgId", orgId));

    for (int attempt = 0; attempt < PledgeRelease.MAX_CAS_RETRIES; attempt++) {
      var items = new ArrayList<TransactWriteItem>();
      items.add(TransactWriteItem.builder().update(Update.builder().tableName(table)
          .key(RunsKeys.run(runId))
          .updateExpression("SET #st = :ret, GSI2SK = :ret, version = version + :one, updatedAt = :now, lastEvent = :le, lastEventData = :led")
          .conditionExpression("#st IN (:picked, :redirected) AND orgId = :org")
          .expressionAttributeNames(Map.of("#st", "state"))
          .expressionAttributeValues(Map.of(
              ":ret", s("RETURNED"), ":picked", s("PICKED_UP"), ":redirected", s("REDIRECTED"),
              ":org", s(orgId), ":one", n(1),
              ":now", s(java.time.Instant.now().toString()), ":le", s("RunReturned"), ":led", s(data)))
          .build()).build());
      items.add(TransactWriteItem.builder().update(Update.builder().tableName(table)
          .key(RunsKeys.alloc(bundleId))
          .updateExpression("SET #s = :available, GSI3PK = :g3, GSI3SK = :b REMOVE runId")
          .conditionExpression("runId = :runId AND #s = :claimed")
          .expressionAttributeNames(Map.of("#s", "status"))
          .expressionAttributeValues(Map.of(
              ":available", s("AVAILABLE"), ":claimed", s("CLAIMED"),
              ":runId", s(runId), ":g3", s("AVAIL#" + orgId), ":b", s(bundleId)))
          .build()).build());
      var pledgeUpdate = PledgeRelease.buildReleaseUpdate(ddb, table, needId, qty);
      int pledgeIdx = -1;
      if (pledgeUpdate != null) {
        pledgeIdx = items.size();
        items.add(pledgeUpdate);
      }
      items.add(TransactWriteItem.builder().update(Update.builder().tableName(table)
          .key(RunsKeys.vol(volId))
          .updateExpression("SET activeClaims = activeClaims - :one")
          .conditionExpression("activeClaims >= :one")
          .expressionAttributeValues(Map.of(":one", n(1)))
          .build()).build());

      try {
        ddb.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(items).build());
        return;
      } catch (TransactionCanceledException e) {
        if (pledgeIdx >= 0 && PledgeRelease.isOnlyItemConditionalFailure(e, pledgeIdx)) {
          continue;   // concurrent PLEDGE update -> re-read PLEDGE and retry
        }
        throw new ApiError(409, "NOT_RETURNABLE", "Run state or bundle changed; refresh and retry");
      }
    }
    throw new ApiError(409, "NOT_RETURNABLE", "Concurrent pledge update; please retry return");
  }
}
