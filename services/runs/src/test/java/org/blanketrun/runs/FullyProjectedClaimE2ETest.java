package org.blanketrun.runs;
import org.blanketrun.common.LocalDynamo;
import org.blanketrun.inventory.*;
import org.blanketrun.needs.*;
import org.blanketrun.org.*;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The capstone: a claim that consumes projections of a real approved volunteer, a real bundle,
 * and a real need. NOTHING is hand-seeded into the Runs table — every ALLOC/PLEDGE/VOL item
 * is produced by the Org/Inventory/Needs services via the projector.
 */
class FullyProjectedClaimE2ETest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  @Test void everythingProjected_thenClaim() {
    String orgTable = "cap_org_" + System.nanoTime();
    String invTable = "cap_inv_" + System.nanoTime();
    String needsTable = "cap_needs_" + System.nanoTime();
    String runsTable = "cap_runs_" + System.nanoTime();
    db.createTable(orgTable); db.createTable(invTable); db.createTable(needsTable); db.createTable(runsTable);

    var projector = new RunsProjector(db.client(), runsTable);

    // Admin approves a volunteer -> VOL#
    new OrgService(db.client(), orgTable)
        .approveUser(new ApproveUserCommand("u1", "org1", "VOLUNTEER", 2))
        .forEach(projector::apply);

    // Collection point logs a bundle -> ALLOC#
    var bundleEvents = new InventoryService(db.client(), invTable)
        .createBundle(new CreateBundleCommand("p1", "LN", "org1", List.of(new BundleLine("BLANKET", "ADULT", 10))));
    String bundleId = bundleEvents.get(0).bundleId();
    bundleEvents.forEach(projector::apply);

    // Shelter posts a need -> PLEDGE#
    var needEvents = new NeedsService(db.client(), needsTable)
        .postNeeds(new PostNeedsCommand("sh1", "org1", "del", List.of(new NeedLine("BLANKET", "ADULT", 25, "TONIGHT"))));
    String needId = needEvents.get(0).needId();
    needEvents.forEach(projector::apply);

    // Claim — consumes all three projections, nothing hand-seeded
    var res = new ClaimService(db.client(), runsTable, 60, new NoopLeaseScheduler())
        .claim(new ClaimCommand(bundleId, needId, "u1", "org1", 0));

    assertEquals("CLAIMED", res.state());
    assertEquals("CLAIMED", item(runsTable, RunsKeys.alloc(bundleId)).get("status").s());
    assertEquals("15", item(runsTable, RunsKeys.pledge(needId)).get("remaining").n());
    assertEquals("1", item(runsTable, RunsKeys.vol("u1")).get("activeClaims").n());
  }

  Map<String,AttributeValue> item(String table, Map<String,AttributeValue> key) {
    return db.client().getItem(GetItemRequest.builder().tableName(table).key(key).consistentRead(true).build()).item();
  }
}
