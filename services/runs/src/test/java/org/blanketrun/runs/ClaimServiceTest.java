package org.blanketrun.runs;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class ClaimServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  @BeforeEach void freshTable(TestInfo info) {
    table = "t_" + Math.abs(info.getDisplayName().hashCode()) + "_" + System.nanoTime();
    db.createTable(table);
    seedAlloc("b1", "org1", 10);
    seedPledge("n1", 25);
    seedVol("u1", 0, 2);
  }
  void seedAlloc(String id, String org, int qty) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("ALLOC#"+id), "SK", s("META"), "status", s("AVAILABLE"),
      "orgId", s(org), "qtyTotal", n(qty), "version", n(1)))).build());
  }
  void seedPledge(String id, int requested) { seedPledge(id, requested, "org1"); }
  void seedPledge(String id, int requested, String org) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("PLEDGE#"+id), "SK", s("META"), "status", s("OPEN"), "orgId", s(org),
      "requested", n(requested), "pledged", n(0), "received", n(0),
      "remaining", n(requested), "version", n(1)))).build());
  }
  void seedVol(String id, int active, int max) { seedVol(id, active, max, "org1"); }
  void seedVol(String id, int active, int max, String org) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("VOL#"+id), "SK", s("META"), "activeClaims", n(active), "maxClaims", n(max),
      "orgId", s(org)))).build());
  }
  Map<String,AttributeValue> get(Map<String,AttributeValue> key) {
    return db.client().getItem(GetItemRequest.builder().tableName(table).key(key).consistentRead(true).build()).item();
  }

  @Test void happyPathClaimsBundleAndPledges() {
    var sched = new NoopLeaseScheduler();
    var svc = new ClaimService(db.client(), table, 60, sched);
    var res = svc.claim(new ClaimCommand("b1", "n1", "u1", "org1", 0));

    assertEquals("CLAIMED", res.state());
    assertNotNull(res.runId());
    assertEquals(res.runId(), sched.lastRunId);

    assertEquals("CLAIMED", get(RunsKeys.alloc("b1")).get("status").s());
    assertEquals("10", get(RunsKeys.pledge("n1")).get("pledged").n());   // full bundle of 10 pledged
    assertEquals("15", get(RunsKeys.pledge("n1")).get("remaining").n()); // 25 - 10
    assertEquals("1", get(RunsKeys.vol("u1")).get("activeClaims").n());
  }

  @Test void crossOrgClaimIsForbidden() {
    var svc = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler());
    var ex = assertThrows(org.blanketrun.common.ApiError.class,
        () -> svc.claim(new ClaimCommand("b1", "n1", "u1", "org2", 0)));   // bundle is org1
    assertEquals(403, ex.status);
    assertEquals("AVAILABLE", get(RunsKeys.alloc("b1")).get("status").s());  // untouched
  }

  @Test void crossOrgNeedClaimForbidden() {
    seedPledge("n2", 25, "org2");                 // need belongs to org2
    var svc = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler());
    var ex = assertThrows(org.blanketrun.common.ApiError.class,
        () -> svc.claim(new ClaimCommand("b1", "n2", "u1", "org1", 0)));   // bundle org1, caller org1
    assertEquals(403, ex.status);
    assertEquals("AVAILABLE", get(RunsKeys.alloc("b1")).get("status").s());
    assertEquals("25", get(RunsKeys.pledge("n2")).get("remaining").n());   // untouched
  }

  @Test void crossOrgVolunteerClaimForbidden() {
    seedVol("u9", 0, 2, "org2");                  // volunteer belongs to org2
    var svc = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler());
    var ex = assertThrows(org.blanketrun.common.ApiError.class,
        () -> svc.claim(new ClaimCommand("b1", "n1", "u9", "org1", 0)));   // bundle+need org1, caller org1
    assertEquals(403, ex.status);
    assertEquals("AVAILABLE", get(RunsKeys.alloc("b1")).get("status").s());
  }

  @Test void cityIdPersistedOnRunFromCommand() {
    var svc = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler());
    var res = svc.claim(new ClaimCommand("b1", "n1", "u1", "org1", "ncr", 0));   // explicit city
    assertEquals("ncr", get(RunsKeys.run(res.runId())).get("cityId").s());
    assertTrue(get(RunsKeys.run(res.runId())).get("lastEventData").s().length() > 0);
  }

  @Test void missingBundleIs404() {
    var svc = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler());
    var ex = assertThrows(org.blanketrun.common.ApiError.class,
        () -> svc.claim(new ClaimCommand("nope", "n1", "u1", "org1", 0)));
    assertEquals(404, ex.status);
  }

  @Test void missingVolunteerRecordGivesClear409() {
    var svc = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler());
    var ex = assertThrows(org.blanketrun.common.ApiError.class,
        () -> svc.claim(new ClaimCommand("b1", "n1", "u-missing", "org1", 0)));
    assertEquals(409, ex.status);
    assertEquals("VOLUNTEER_NOT_READY", ex.code);
  }

  @Test void claimLimitReachedIncludesActiveAndMax() {
    seedVol("u-full", 2, 2);
    var svc = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler());
    var ex = assertThrows(org.blanketrun.common.ApiError.class,
        () -> svc.claim(new ClaimCommand("b1", "n1", "u-full", "org1", 0)));
    assertEquals(409, ex.status);
    assertEquals("CLAIM_LIMIT_REACHED", ex.code);
    assertTrue(ex.getMessage().contains("2/2"));
  }
}
