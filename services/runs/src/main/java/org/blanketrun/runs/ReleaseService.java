package org.blanketrun.runs;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.EventJson;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.*;

/** Run lifecycle: volunteer releases a CLAIMED run (US-33). Frees the bundle + pledge. Owner-authorized. */
public class ReleaseService {
  private final DynamoDbClient ddb;
  private final String table;
  public ReleaseService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public void release(String actorId, String runId) {
    var run = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.run(runId)).consistentRead(true).build()).item();
    if (run == null || run.isEmpty()) throw new ApiError(404, "RUN_NOT_FOUND", "Run not found");
    if (!run.get("volunteerId").s().equals(actorId)) throw new ApiError(403, "FORBIDDEN", "Not your run");
    String bundleId = run.get("bundleId").s();
    String needId = run.get("needId").s();
    String volId = run.get("volunteerId").s();
    String orgId = run.get("orgId").s();
    int qty = Integer.parseInt(run.get("qty").n());
    String data = EventJson.data(Map.of("runId", runId, "bundleId", bundleId, "needId", needId));

    for (int attempt = 0; attempt < PledgeRelease.MAX_CAS_RETRIES; attempt++) {
      var items = new java.util.ArrayList<TransactWriteItem>();
      items.add(TransactWriteItem.builder().update(Update.builder().tableName(table)
          .key(RunsKeys.run(runId))
          .updateExpression("SET #st = :rel, version = version + :one, updatedAt = :now, lastEvent = :le, lastEventData = :led")
          .conditionExpression("#st = :claimed")
          .expressionAttributeNames(Map.of("#st", "state"))
          .expressionAttributeValues(Map.of(":rel", s("RELEASED"), ":claimed", s("CLAIMED"),
              ":one", n(1), ":now", s(java.time.Instant.now().toString()), ":le", s("RunReleased"), ":led", s(data)))
          .build()).build());
      items.add(TransactWriteItem.builder().update(Update.builder().tableName(table)
          .key(RunsKeys.alloc(bundleId))
          // Back to AVAILABLE -> restore the sparse GSI3 board keys that the claim removed.
          .updateExpression("SET #s = :available, GSI3PK = :g3, GSI3SK = :b REMOVE runId")
          .conditionExpression("runId = :runId")
          .expressionAttributeNames(Map.of("#s", "status"))
          .expressionAttributeValues(Map.of(":available", s("AVAILABLE"), ":runId", s(runId),
              ":g3", s("AVAIL#" + orgId), ":b", s(bundleId)))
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
          continue;   // concurrent PLEDGE update (e.g. receipt) -> re-read PLEDGE and retry
        }
        throw new ApiError(409, "NOT_RELEASABLE", "Run is not in CLAIMED state");
      }
    }
    throw new ApiError(409, "NOT_RELEASABLE", "Concurrent pledge update; please retry release");
  }
}
