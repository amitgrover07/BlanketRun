package org.blanketrun.runs;

import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;

import java.util.HashMap;
import java.util.Map;

import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

/** GET /runs/mine read model: a volunteer sees only their own runs, via the GSI1 VOL# partition. */
class RunsMineQueryServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  RunsMineQueryService q;
  @BeforeEach void fresh(TestInfo info) {
    table = "mine_" + Math.abs(info.getDisplayName().hashCode()) + "_" + System.nanoTime();
    db.createTable(table);
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("ALLOC#b1"), "SK", s("META"), "status", s("AVAILABLE"),
      "orgId", s("org1"), "qtyTotal", n(10), "version", n(1)))).build());
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("PLEDGE#n1"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
      "requested", n(25), "pledged", n(0), "received", n(0), "remaining", n(25), "version", n(1)))).build());
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("VOL#u1"), "SK", s("META"), "activeClaims", n(0), "maxClaims", n(5), "orgId", s("org1")))).build());
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("VOL#u2"), "SK", s("META"), "activeClaims", n(0), "maxClaims", n(5), "orgId", s("org1")))).build());
    q = new RunsMineQueryService(db.client(), table);
  }

  @Test void listsOnlyMyRunsWithState() {
    var svc = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler());
    var mine = svc.claim(new ClaimCommand("b1", "n1", "u1", "org1", 0));

    var u1 = q.listMine("u1");
    assertEquals(1, u1.size());
    assertEquals(mine.runId(), u1.get(0).get("runId"));
    assertEquals("CLAIMED", u1.get(0).get("state"));
    assertEquals("b1", u1.get(0).get("bundleId"));
    assertEquals("n1", u1.get(0).get("needId"));
    // pickup-code hash and outbox columns must never leak into the read model
    assertFalse(u1.get(0).containsKey("pickupCodeHash"));
    assertFalse(u1.get(0).containsKey("lastEventData"));

    assertEquals(0, q.listMine("u2").size());   // another volunteer sees nothing
  }
}
