package org.blanketrun.runs;
import org.blanketrun.common.LocalDynamo;
import org.blanketrun.common.NeedEventPayload;
import org.blanketrun.needs.*;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

/** Needs -> projection -> claim, end to end against embedded DynamoDB Local. */
class NeedToClaimE2ETest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  @Test void postNeed_project_thenClaimConsumesIt() {
    String needsTable = "e2e_needs_" + System.nanoTime();
    String runsTable = "e2e_runs_" + System.nanoTime();
    db.createTable(needsTable);
    db.createTable(runsTable);

    // 1. Shelter posts a real need via the Needs service
    var needsSvc = new NeedsService(db.client(), needsTable);
    List<NeedEventPayload> events = needsSvc.postNeeds(new PostNeedsCommand(
        "sh1", "org1", "del", List.of(new NeedLine("BLANKET", "ADULT", 25, "TONIGHT"))));
    String needId = events.get(0).needId();

    // 2. The Runs projector turns the NeedPosted event into a PLEDGE# (carrying orgId)
    var projector = new RunsProjector(db.client(), runsTable);
    events.forEach(projector::apply);

    // 3. Seed the matching available bundle + volunteer (Inventory/Org projections are a later slice)
    db.client().putItem(PutItemRequest.builder().tableName(runsTable).item(new HashMap<>(Map.of(
      "PK", s("ALLOC#b1"), "SK", s("META"), "status", s("AVAILABLE"),
      "orgId", s("org1"), "qtyTotal", n(10), "version", n(1)))).build());
    db.client().putItem(PutItemRequest.builder().tableName(runsTable).item(new HashMap<>(Map.of(
      "PK", s("VOL#u1"), "SK", s("META"), "activeClaims", n(0), "maxClaims", n(2), "orgId", s("org1")))).build());

    // 4. Volunteer claims against the projected need
    var claim = new ClaimService(db.client(), runsTable, 60, new NoopLeaseScheduler());
    var res = claim.claim(new ClaimCommand("b1", needId, "u1", "org1", 0));

    assertEquals("CLAIMED", res.state());
    var pledge = db.client().getItem(GetItemRequest.builder().tableName(runsTable)
        .key(RunsKeys.pledge(needId)).consistentRead(true).build()).item();
    assertEquals("10", pledge.get("pledged").n());
    assertEquals("15", pledge.get("remaining").n());   // 25 requested - 10 pledged
  }
}
