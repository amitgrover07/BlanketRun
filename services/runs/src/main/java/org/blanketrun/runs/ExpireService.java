package org.blanketrun.runs;
import org.blanketrun.common.EventJson;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.*;

public class ExpireService {
  private final DynamoDbClient ddb;
  private final String table;
  public ExpireService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public boolean expire(String runId) {
    var run = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.run(runId)).consistentRead(true).build()).item();
    if (run == null || run.isEmpty() || !"CLAIMED".equals(run.get("state").s())) return false;
    String bundleId = run.get("bundleId").s();
    String needId = run.get("needId").s();
    String volId = run.get("volunteerId").s();
    String orgId = run.get("orgId").s();
    int qty = Integer.parseInt(run.get("qty").n());
    String led = EventJson.data(Map.of("type", "RunExpired", "runId", runId,
        "bundleId", bundleId, "needId", needId, "volunteerId", volId));

    for (int attempt = 0; attempt < PledgeRelease.MAX_CAS_RETRIES; attempt++) {
      var items = new java.util.ArrayList<TransactWriteItem>();
      items.add(TransactWriteItem.builder().update(Update.builder().tableName(table)
          .key(RunsKeys.run(runId))
          .updateExpression("SET #s = :expired, version = version + :one, updatedAt = :now, lastEvent = :le, lastEventData = :led")
          .conditionExpression("#s = :claimed")
          .expressionAttributeNames(Map.of("#s", "state"))
          .expressionAttributeValues(Map.of(":expired", s("EXPIRED"), ":claimed", s("CLAIMED"), ":one", n(1),
              ":now", s(java.time.Instant.now().toString()), ":le", s("RunExpired"), ":led", s(led)))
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
        return true;
      } catch (TransactionCanceledException e) {
        // reasons[0] is the RUN-state update. A conditional failure there means the run is no longer
        // CLAIMED (already delivered / released / redirected / expired) — expiry is a correct no-op.
        var reasons = e.cancellationReasons();
        if (reasons != null && !reasons.isEmpty()
            && "ConditionalCheckFailed".equals(reasons.get(0).code())) {
          return false;
        }
        if (pledgeIdx >= 0 && PledgeRelease.isOnlyItemConditionalFailure(e, pledgeIdx)
            && attempt + 1 < PledgeRelease.MAX_CAS_RETRIES) {
          continue;   // concurrent PLEDGE update -> re-read PLEDGE and retry
        }
        // Any other cancellation (TransactionConflict, throttling, or a downstream conditional failure
        // implying inconsistent state) must NOT be reported as a benign no-op: rethrow so the async
        // ExpireFn invocation is retried (and ultimately hits the DLQ / is swept up by reconciliation).
        throw e;
      }
    }
    return false;
  }
}
