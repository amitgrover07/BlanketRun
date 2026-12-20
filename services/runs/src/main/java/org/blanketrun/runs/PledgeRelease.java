package org.blanketrun.runs;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.n;

/**
 * Shared CAS builder for releasing a run's pledged quantity back from PLEDGE# without ever
 * driving {@code pledged} or {@code remaining} negative (even when a shelter receipt already
 * consumed {@code pledged} while the run was in-flight).
 */
final class PledgeRelease {
  static final int MAX_CAS_RETRIES = 4;

  private PledgeRelease() {}

  static TransactWriteItem buildReleaseUpdate(DynamoDbClient ddb, String table, String needId, int qty) {
    var p = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.pledge(needId)).consistentRead(true).build()).item();
    if (p == null || p.isEmpty()) return null;
    int curPledged = p.get("pledged") != null ? Integer.parseInt(p.get("pledged").n()) : 0;
    int curReceived = p.get("received") != null ? Integer.parseInt(p.get("received").n()) : 0;
    int curRequested = p.get("requested") != null ? Integer.parseInt(p.get("requested").n()) : 0;
    int newPledged = Math.max(0, curPledged - qty);
    int newRemaining = Math.max(0, curRequested - newPledged - curReceived);
    return TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.pledge(needId))
        .updateExpression("SET pledged = :np, remaining = :nr")
        .conditionExpression("attribute_exists(PK) AND pledged = :op AND received = :orc AND requested = :oreq")
        .expressionAttributeValues(Map.of(
            ":np", n(newPledged), ":nr", n(newRemaining),
            ":op", n(curPledged), ":orc", n(curReceived), ":oreq", n(curRequested)))
        .build()).build();
  }

  static boolean isOnlyItemConditionalFailure(TransactionCanceledException e, int index) {
    var reasons = e.cancellationReasons();
    if (reasons == null || index >= reasons.size()) return false;
    for (int i = 0; i < reasons.size(); i++) {
      String code = reasons.get(i).code();
      if (i == index) {
        if (!"ConditionalCheckFailed".equals(code)) return false;
      } else if (code != null && !"None".equals(code)) {
        return false;
      }
    }
    return true;
  }
}
