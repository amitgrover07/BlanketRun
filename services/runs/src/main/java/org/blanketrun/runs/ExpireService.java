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
    int qty = Integer.parseInt(run.get("qty").n());

    var tx = TransactWriteItemsRequest.builder().transactItems(
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.run(runId))
        .updateExpression("SET #s = :expired, version = version + :one, updatedAt = :now, lastEvent = :le, lastEventData = :led")
        .conditionExpression("#s = :claimed")
        .expressionAttributeNames(Map.of("#s", "state"))
        .expressionAttributeValues(Map.of(":expired", s("EXPIRED"), ":claimed", s("CLAIMED"), ":one", n(1),
            ":now", s(java.time.Instant.now().toString()), ":le", s("RunExpired"),
            ":led", s(EventJson.data(Map.of("type", "RunExpired", "runId", runId,
                "bundleId", bundleId, "needId", needId, "volunteerId", volId)))))
        .build()).build(),
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.alloc(bundleId))
        .updateExpression("SET #s = :available REMOVE runId")
        .conditionExpression("runId = :runId")
        .expressionAttributeNames(Map.of("#s", "status"))
        .expressionAttributeValues(Map.of(":available", s("AVAILABLE"), ":runId", s(runId)))
        .build()).build(),
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.pledge(needId))
        .updateExpression("SET pledged = pledged - :q, remaining = remaining + :q")
        .conditionExpression("pledged >= :q")   // never drive pledged negative
        .expressionAttributeValues(Map.of(":q", n(qty)))
        .build()).build(),
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.vol(volId))
        .updateExpression("SET activeClaims = activeClaims - :one")
        .expressionAttributeValues(Map.of(":one", n(1)))
        .build()).build()
    ).build();

    try { ddb.transactWriteItems(tx); return true; }
    catch (TransactionCanceledException e) { return false; }
  }
}
