package org.blanketrun.runs;
import org.blanketrun.common.LocalDynamo;
import org.blanketrun.common.UserEventPayload;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class RunsProjectorUserTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  RunsProjector proj;
  @BeforeEach void fresh() {
    table = "proju_" + System.nanoTime();
    db.createTable(table);
    proj = new RunsProjector(db.client(), table);
  }
  Map<String,AttributeValue> vol(String userId) {
    return db.client().getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.vol(userId)).consistentRead(true).build()).item();
  }

  @Test void approvedCreatesVolLoad() {
    proj.apply(new UserEventPayload(UserEventPayload.APPROVED, "u1", "org1", 2, 1));
    var v = vol("u1");
    assertEquals("0", v.get("activeClaims").n());
    assertEquals("2", v.get("maxClaims").n());
    assertEquals("org1", v.get("orgId").s());
    assertEquals("1", v.get("userVersion").n());
  }

  @Test void approvedIsIdempotent() {
    var e = new UserEventPayload(UserEventPayload.APPROVED, "u1", "org1", 2, 1);
    proj.apply(e);
    // simulate an in-flight claim bumping activeClaims, then a redelivered approval
    db.client().updateItem(UpdateItemRequest.builder().tableName(table)
        .key(RunsKeys.vol("u1")).updateExpression("SET activeClaims = :one")
        .expressionAttributeValues(Map.of(":one", n(1))).build());
    proj.apply(e);   // must NOT reset activeClaims back to 0
    assertEquals("1", vol("u1").get("activeClaims").n());
  }
}
