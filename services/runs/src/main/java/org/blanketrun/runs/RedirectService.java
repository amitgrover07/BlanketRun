package org.blanketrun.runs;
import org.blanketrun.common.ApiError;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.*;

/**
 * Mid-route redirect write (architecture §7 last step; lifecycle §14.2 -> REDIRECTED).
 * Atomically moves a run's pledge from its current need to a new one.
 */
public class RedirectService {
  private final DynamoDbClient ddb;
  private final String table;
  public RedirectService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public void redirect(String runId, String newNeedId, int qtyMin) {
    var run = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.run(runId)).consistentRead(true).build()).item();
    if (run == null || run.isEmpty()) throw new ApiError(404, "RUN_NOT_FOUND", "Run not found");
    String state = run.get("state").s();
    if (!"CLAIMED".equals(state) && !"PICKED_UP".equals(state))
      throw new ApiError(409, "RUN_NOT_REDIRECTABLE", "Run is not in a redirectable state");

    String oldNeedId = run.get("needId").s();
    String orgId = run.get("orgId").s();
    int runQty = Integer.parseInt(run.get("qty").n());
    int q = qtyMin > 0 ? Math.min(runQty, qtyMin) : runQty;

    var tx = TransactWriteItemsRequest.builder().transactItems(
      // 1) release from the old need
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.pledge(oldNeedId))
        .updateExpression("SET pledged = pledged - :q, remaining = remaining + :q")
        .conditionExpression("attribute_exists(PK)")
        .expressionAttributeValues(Map.of(":q", n(q)))
        .build()).build(),
      // 2) pledge against the new need (must be open, have room, same org)
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.pledge(newNeedId))
        .updateExpression("SET pledged = pledged + :q, remaining = remaining - :q")
        .conditionExpression("#s = :open AND remaining >= :q AND orgId = :org")
        .expressionAttributeNames(Map.of("#s", "status"))
        .expressionAttributeValues(Map.of(":q", n(q), ":open", s("OPEN"), ":org", s(orgId)))
        .build()).build(),
      // 3) point the run at the new need
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.run(runId))
        .updateExpression("SET needId = :new, GSI2PK = :g2, #st = :red")
        .expressionAttributeNames(Map.of("#st", "state"))
        .expressionAttributeValues(Map.of(":new", s(newNeedId), ":g2", s("NEED#" + newNeedId), ":red", s("REDIRECTED")))
        .build()).build()
    ).build();

    try {
      ddb.transactWriteItems(tx);
    } catch (TransactionCanceledException e) {
      throw new ApiError(409, "REDIRECT_TARGET_UNAVAILABLE", "Redirect target need is unavailable");
    }
  }
}
