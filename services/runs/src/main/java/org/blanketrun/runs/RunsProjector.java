package org.blanketrun.runs;
import org.blanketrun.common.NeedEventPayload;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.*;

/**
 * Maintains PLEDGE# projections in RunsTable from Needs domain events.
 * In production these arrive via DynamoDB Streams -> EventBridge -> Lambda; here apply() is called directly.
 */
public class RunsProjector {
  private final DynamoDbClient ddb;
  private final String table;
  public RunsProjector(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public void apply(NeedEventPayload e) {
    switch (e.type()) {
      case NeedEventPayload.POSTED -> posted(e);
      case NeedEventPayload.CHANGED -> changed(e);
      case NeedEventPayload.RECEIVED -> received(e);
      case NeedEventPayload.CANCELLED -> cancelled(e);
      default -> { /* unknown event types ignored */ }
    }
  }

  private void posted(NeedEventPayload e) {
    try {
      ddb.putItem(PutItemRequest.builder().tableName(table).item(Map.ofEntries(
          Map.entry("PK", s("PLEDGE#" + e.needId())), Map.entry("SK", s("META")),
          Map.entry("shelterId", s(e.shelterId())), Map.entry("orgId", s(e.orgId())),
          Map.entry("itemType", s(e.itemType())),
          Map.entry("requested", n(e.requested())), Map.entry("pledged", n(0)),
          Map.entry("received", n(0)), Map.entry("remaining", n(e.requested())),
          Map.entry("status", s("OPEN")), Map.entry("version", n(1))))
          .conditionExpression("attribute_not_exists(PK)").build());
    } catch (ConditionalCheckFailedException idempotent) { /* already projected */ }
  }

  private void changed(NeedEventPayload e) {
    var cur = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.pledge(e.needId())).consistentRead(true).build()).item();
    if (cur == null || cur.isEmpty()) return;
    int pledged = Integer.parseInt(cur.get("pledged").n());
    int received = Integer.parseInt(cur.get("received").n());
    int remaining = e.requested() - pledged - received;
    ddb.updateItem(UpdateItemRequest.builder().tableName(table)
        .key(RunsKeys.pledge(e.needId()))
        .updateExpression("SET requested = :r, remaining = :rem")
        .expressionAttributeValues(Map.of(":r", n(e.requested()), ":rem", n(remaining)))
        .build());
  }

  private void received(NeedEventPayload e) {
    ddb.updateItem(UpdateItemRequest.builder().tableName(table)
        .key(RunsKeys.pledge(e.needId()))
        .updateExpression("SET received = received + :d, remaining = remaining - :d")
        .conditionExpression("attribute_exists(PK)")
        .expressionAttributeValues(Map.of(":d", n(e.receivedDelta()))).build());
  }

  private void cancelled(NeedEventPayload e) {
    ddb.updateItem(UpdateItemRequest.builder().tableName(table)
        .key(RunsKeys.pledge(e.needId()))
        .updateExpression("SET #s = :c")
        .conditionExpression("attribute_exists(PK)")
        .expressionAttributeNames(Map.of("#s", "status"))
        .expressionAttributeValues(Map.of(":c", s("CANCELLED"))).build());
  }
}
