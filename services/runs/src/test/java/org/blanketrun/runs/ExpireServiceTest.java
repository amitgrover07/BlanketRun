package org.blanketrun.runs;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class ExpireServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  @BeforeEach void fresh() {
    table = "exp_" + System.nanoTime();
    db.createTable(table);
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("ALLOC#b1"), "SK", s("META"), "status", s("AVAILABLE"),
      "orgId", s("org1"), "qtyTotal", n(10), "version", n(1)))).build());
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("PLEDGE#n1"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
      "requested", n(25), "pledged", n(0), "received", n(0), "remaining", n(25), "version", n(1)))).build());
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("VOL#u1"), "SK", s("META"), "activeClaims", n(0), "maxClaims", n(2), "orgId", s("org1")))).build());
  }
  Map<String,AttributeValue> get(Map<String,AttributeValue> k) {
    return db.client().getItem(GetItemRequest.builder().tableName(table).key(k).consistentRead(true).build()).item();
  }

  @Test void expiryReleasesBundleAndPledge() {
    var claim = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler());
    var res = claim.claim(new ClaimCommand("b1", "n1", "u1", "org1", 0));
    var exp = new ExpireService(db.client(), table);

    assertTrue(exp.expire(res.runId()));
    assertEquals("AVAILABLE", get(RunsKeys.alloc("b1")).get("status").s());
    assertEquals("0", get(RunsKeys.pledge("n1")).get("pledged").n());
    assertEquals("25", get(RunsKeys.pledge("n1")).get("remaining").n());
    assertEquals("0", get(RunsKeys.vol("u1")).get("activeClaims").n());
    assertEquals("EXPIRED", get(RunsKeys.run(res.runId())).get("state").s());

    assertFalse(exp.expire(res.runId()), "second expire is a harmless no-op");
  }
}
