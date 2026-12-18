package org.blanketrun.runs;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

/** CLAIMED -> PICKED_UP -> DELIVERED, and the release path (PRD §14.2 state machine). */
class RunLifecycleTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  @BeforeEach void fresh() {
    table = "life_" + System.nanoTime();
    db.createTable(table);
    put(Map.of("PK", s("ALLOC#b1"), "SK", s("META"), "status", s("AVAILABLE"),
        "orgId", s("org1"), "qtyTotal", n(10), "version", n(1)));
    put(Map.of("PK", s("PLEDGE#n1"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
        "requested", n(25), "pledged", n(0), "received", n(0), "remaining", n(25), "version", n(1)));
    put(Map.of("PK", s("VOL#u1"), "SK", s("META"), "activeClaims", n(0), "maxClaims", n(2), "orgId", s("org1")));
  }
  void put(Map<String,AttributeValue> item) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(item)).build());
  }
  Map<String,AttributeValue> get(Map<String,AttributeValue> k) {
    return db.client().getItem(GetItemRequest.builder().tableName(table).key(k).consistentRead(true).build()).item();
  }
  String claim() {
    return new ClaimService(db.client(), table, 60, new NoopLeaseScheduler())
        .claim(new ClaimCommand("b1", "n1", "u1", "org1", 0)).runId();
  }

  @Test void claimPickupDeliver() {
    String runId = claim();
    new PickupService(db.client(), table).pickup("u1", "org1", false, runId);
    assertEquals("PICKED_UP", get(RunsKeys.run(runId)).get("state").s());

    new DeliveryService(db.client(), table).deliver("u1", runId);
    assertEquals("DELIVERED", get(RunsKeys.run(runId)).get("state").s());
    assertEquals("DONE", get(RunsKeys.alloc("b1")).get("status").s());
    assertEquals("0", get(RunsKeys.vol("u1")).get("activeClaims").n());   // volunteer freed
  }

  @Test void claimPickupRedirectDeliver() {
    put(Map.of("PK", s("PLEDGE#n2"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
        "requested", n(30), "pledged", n(0), "received", n(0), "remaining", n(30), "version", n(1)));
    String runId = claim();
    new PickupService(db.client(), table).pickup("u1", "org1", false, runId);
    new RedirectService(db.client(), table).redirect("u1", "org1", runId, "n2", 0);
    assertEquals("REDIRECTED", get(RunsKeys.run(runId)).get("state").s());
    new DeliveryService(db.client(), table).deliver("u1", runId);   // must deliver from REDIRECTED (P0-4)
    assertEquals("DELIVERED", get(RunsKeys.run(runId)).get("state").s());
  }

  @Test void deliverByNonOwnerForbidden() {
    String runId = claim();
    new PickupService(db.client(), table).pickup("u1", "org1", false, runId);
    var ex = assertThrows(ApiError.class, () -> new DeliveryService(db.client(), table).deliver("u2", runId));
    assertEquals(403, ex.status);
  }

  @Test void pickupRequiresClaimedState() {
    String runId = claim();
    new PickupService(db.client(), table).pickup("u1", "org1", false, runId);
    var ex = assertThrows(ApiError.class, () -> new PickupService(db.client(), table).pickup("u1", "org1", false, runId));
    assertEquals(409, ex.status);   // already picked up
  }

  @Test void releaseFreesBundleAndPledge() {
    String runId = claim();
    new ReleaseService(db.client(), table).release("u1", runId);
    assertEquals("RELEASED", get(RunsKeys.run(runId)).get("state").s());
    assertEquals("AVAILABLE", get(RunsKeys.alloc("b1")).get("status").s());
    assertEquals("25", get(RunsKeys.pledge("n1")).get("remaining").n());
    assertEquals("0", get(RunsKeys.vol("u1")).get("activeClaims").n());
  }

  @Test void releaseByNonOwnerForbidden() {
    String runId = claim();
    var ex = assertThrows(ApiError.class, () -> new ReleaseService(db.client(), table).release("u2", runId));
    assertEquals(403, ex.status);
  }
}
