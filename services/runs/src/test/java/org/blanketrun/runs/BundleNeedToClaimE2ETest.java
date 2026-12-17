package org.blanketrun.runs;
import org.blanketrun.common.BundleEventPayload;
import org.blanketrun.common.LocalDynamo;
import org.blanketrun.common.NeedEventPayload;
import org.blanketrun.inventory.*;
import org.blanketrun.needs.*;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

/** Inventory + Needs -> projection -> claim, fully end to end. Only the volunteer is hand-seeded. */
class BundleNeedToClaimE2ETest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  @Test void createBundleAndNeed_project_thenClaim() {
    String invTable = "e2e_inv_" + System.nanoTime();
    String needsTable = "e2e_needs_" + System.nanoTime();
    String runsTable = "e2e_runs_" + System.nanoTime();
    db.createTable(invTable);
    db.createTable(needsTable);
    db.createTable(runsTable);

    var projector = new RunsProjector(db.client(), runsTable);

    // 1. Collection point logs a real bundle -> project to ALLOC#
    var inv = new InventoryService(db.client(), invTable);
    List<BundleEventPayload> bundleEvents = inv.createBundle(new CreateBundleCommand(
        "p1", "LN", "org1", List.of(new BundleLine("BLANKET", "ADULT", 10))));
    String bundleId = bundleEvents.get(0).bundleId();
    bundleEvents.forEach(projector::apply);

    // 2. Shelter posts a real need -> project to PLEDGE#
    var needs = new NeedsService(db.client(), needsTable);
    List<NeedEventPayload> needEvents = needs.postNeeds(new PostNeedsCommand(
        "sh1", "org1", "del", List.of(new NeedLine("BLANKET", "ADULT", 25, "TONIGHT"))));
    String needId = needEvents.get(0).needId();
    needEvents.forEach(projector::apply);

    // 3. Only the volunteer load is seeded directly (Org projection is a later slice)
    db.client().putItem(PutItemRequest.builder().tableName(runsTable).item(new HashMap<>(Map.of(
      "PK", s("VOL#u1"), "SK", s("META"), "activeClaims", n(0), "maxClaims", n(2), "orgId", s("org1")))).build());

    // 4. Claim consumes the projected bundle + need
    var claim = new ClaimService(db.client(), runsTable, 60, new NoopLeaseScheduler());
    var res = claim.claim(new ClaimCommand(bundleId, needId, "u1", "org1", 0));

    assertEquals("CLAIMED", res.state());
    assertEquals("CLAIMED", db.client().getItem(GetItemRequest.builder().tableName(runsTable)
        .key(RunsKeys.alloc(bundleId)).consistentRead(true).build()).item().get("status").s());
    var pledge = db.client().getItem(GetItemRequest.builder().tableName(runsTable)
        .key(RunsKeys.pledge(needId)).consistentRead(true).build()).item();
    assertEquals("10", pledge.get("pledged").n());
    assertEquals("15", pledge.get("remaining").n());
  }
}
