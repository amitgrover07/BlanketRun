package org.blanketrun.runs;

import org.blanketrun.common.BundleEventPayload;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.util.*;

import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class BundleBoardQueryServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  RunsProjector projector;
  BundleBoardQueryService svc;

  @BeforeEach void fresh() {
    table = "board_" + System.nanoTime();
    db.createTable(table);
    projector = new RunsProjector(db.client(), table);
    svc = new BundleBoardQueryService(db.client(), table);
  }

  private void createBundle(String bundleId, String org, String point, int qty) {
    projector.apply(new BundleEventPayload(BundleEventPayload.CREATED, bundleId, org, point, qty, 1));
  }
  private void seedPledge(String need) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
        "PK", s("PLEDGE#" + need), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
        "requested", n(25), "pledged", n(0), "received", n(0), "remaining", n(25), "version", n(1)))).build());
  }
  private void seedVol(String vol) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
        "PK", s("VOL#" + vol), "SK", s("META"), "activeClaims", n(0), "maxClaims", n(2),
        "orgId", s("org1")))).build());
  }
  private Set<String> boardIds(String org) {
    var out = new HashSet<String>();
    for (var b : svc.listAvailable(org)) out.add((String) b.get("bundleId"));
    return out;
  }

  @Test void listsAvailableBundlesOrgScopedWithFields() {
    createBundle("b1", "org1", "p1", 10);
    createBundle("b2", "org2", "p2", 5);   // other org

    var list = svc.listAvailable("org1");
    assertEquals(1, list.size());
    assertEquals("b1", list.get(0).get("bundleId"));
    assertEquals("p1", list.get(0).get("pointId"));
    assertEquals(10, list.get(0).get("qtyTotal"));
    assertFalse(boardIds("org1").contains("b2"), "other org's bundle is not visible");
  }

  @Test void claimRemovesFromBoardAndExpireRestoresIt() {
    createBundle("b1", "org1", "p1", 10);
    seedPledge("n1");
    seedVol("u1");
    assertTrue(boardIds("org1").contains("b1"), "available before claim");

    var res = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler())
        .claim(new ClaimCommand("b1", "n1", "u1", "org1", 0));
    assertFalse(boardIds("org1").contains("b1"), "claim removes the bundle from the board");

    assertTrue(new ExpireService(db.client(), table).expire(res.runId()));
    assertTrue(boardIds("org1").contains("b1"), "expiry puts it back on the board");
  }

  @Test void releaseRestoresToBoard() {
    createBundle("b1", "org1", "p1", 10);
    seedPledge("n1");
    seedVol("u1");
    var res = new ClaimService(db.client(), table, 60, new NoopLeaseScheduler())
        .claim(new ClaimCommand("b1", "n1", "u1", "org1", 0));
    assertFalse(boardIds("org1").contains("b1"));

    new ReleaseService(db.client(), table).release("u1", res.runId());
    assertTrue(boardIds("org1").contains("b1"), "release puts it back on the board");
  }

  @Test void voidRemovesFromBoard() {
    createBundle("b1", "org1", "p1", 10);
    assertTrue(boardIds("org1").contains("b1"));
    projector.apply(new BundleEventPayload(BundleEventPayload.VOIDED, "b1", "org1", "p1", 10, 2));
    assertFalse(boardIds("org1").contains("b1"), "voided bundle drops off the board");
  }
}
