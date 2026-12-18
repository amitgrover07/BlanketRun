package org.blanketrun.runs;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ProjectionLambdaTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  @Test void appliesEventBridgeEventToProjection() {
    String table = "pl_" + System.nanoTime();
    db.createTable(table);
    var lambda = new ProjectionLambda(new ProjectionHandler(new RunsProjector(db.client(), table)));

    // shape EventBridge delivers to the Lambda
    Map<String, Object> event = Map.of(
        "detail-type", "NeedPosted",
        "source", "blanketrun.needs",
        "detail", Map.of("orgId", "org1", "data", Map.of(
            "type", "NeedPosted", "needId", "need1", "shelterId", "sh1", "orgId", "org1",
            "itemType", "BLANKET", "requested", 25, "receivedDelta", 0, "version", 1)));

    lambda.handleRequest(event, null);

    var p = db.client().getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.pledge("need1")).consistentRead(true).build()).item();
    assertEquals("25", p.get("remaining").n());
    assertEquals("org1", p.get("orgId").s());
  }
}
