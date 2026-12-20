package org.blanketrun.runs;

import org.blanketrun.common.ApiError;
import org.blanketrun.common.LocalDynamo;
import org.blanketrun.common.NeedEventPayload;
import org.blanketrun.inventory.BundleLine;
import org.blanketrun.inventory.CreateBundleCommand;
import org.blanketrun.inventory.InventoryService;
import org.blanketrun.needs.NeedLine;
import org.blanketrun.needs.NeedsService;
import org.blanketrun.needs.PostNeedsCommand;
import org.blanketrun.needs.UpdateNeedCommand;
import org.blanketrun.org.ApproveUserCommand;
import org.blanketrun.org.OrgService;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end verification of the core Blanket Run stock-consistency invariants:
 *   1. Receipts (walk-in or delivery) propagate cleanly to RunsTable PLEDGE# out-of-order safely.
 *   2. Release, expire, and redirect never deadlock or drive pledged/remaining negative when a
 *      shelter receipt consumed pledged quantities while a run was in-flight.
 *   3. Multi-hop mid-route redirect works after PICKED_UP -> REDIRECTED -> REDIRECTED.
 *   4. Bundle item descriptions and mid-route need status changes surface on query boards.
 */
class MidRouteStockConsistencyTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String orgT, invT, needsT, runsT;
  OrgService orgSvc;
  InventoryService invSvc;
  NeedsService needsSvc;
  RunsProjector proj;
  ClaimService claimSvc;
  PickupService pickupSvc;
  ReleaseService releaseSvc;
  ExpireService expireSvc;
  RedirectService redirectSvc;
  DeliveryService deliverySvc;
  ReturnService returnSvc;
  ReconciliationService reconSvc;
  BundleBoardQueryService boardSvc;
  RunsMineQueryService mineSvc;
  RunsActiveQueryService activeSvc;

  @BeforeEach void fresh() {
    long n = System.nanoTime();
    orgT = "m_org_" + n; invT = "m_inv_" + n; needsT = "m_needs_" + n; runsT = "m_runs_" + n;
    for (String t : new String[]{orgT, invT, needsT, runsT}) db.createTable(t);
    orgSvc = new OrgService(db.client(), orgT);
    invSvc = new InventoryService(db.client(), invT);
    needsSvc = new NeedsService(db.client(), needsT);
    proj = new RunsProjector(db.client(), runsT);
    claimSvc = new ClaimService(db.client(), runsT, 60, new NoopLeaseScheduler());
    pickupSvc = new PickupService(db.client(), runsT);
    releaseSvc = new ReleaseService(db.client(), runsT);
    expireSvc = new ExpireService(db.client(), runsT);
    redirectSvc = new RedirectService(db.client(), runsT);
    deliverySvc = new DeliveryService(db.client(), runsT);
    returnSvc = new ReturnService(db.client(), runsT);
    reconSvc = new ReconciliationService(db.client(), runsT, expireSvc);
    boardSvc = new BundleBoardQueryService(db.client(), runsT);
    mineSvc = new RunsMineQueryService(db.client(), runsT);
    activeSvc = new RunsActiveQueryService(db.client(), runsT);

    orgSvc.approveUser(new ApproveUserCommand("u1", "org1", "VOLUNTEER", 3)).forEach(proj::apply);
    orgSvc.approveUser(new ApproveUserCommand("u2", "org1", "VOLUNTEER", 3)).forEach(proj::apply);
  }

  @Test void walkInReceiptFulfillsNeed_blocksNewClaims_andStillAllowsReleaseWithoutNegativeDrift() {
    var b1 = invSvc.createBundle(new CreateBundleCommand("p1", "CP", "org1",
        List.of(new BundleLine("BLANKET", "ADULT", 10)))).get(0);
    var b2 = invSvc.createBundle(new CreateBundleCommand("p1", "CP", "org1",
        List.of(new BundleLine("BLANKET", "ADULT", 10)))).get(0);
    proj.apply(b1);
    proj.apply(b2);

    var n1 = needsSvc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 10, "48H")))).get(0);
    proj.apply(n1);

    // Volunteer u1 claims b1 for n1
    var run1 = claimSvc.claim(new ClaimCommand(b1.bundleId(), n1.needId(), "u1", "org1", 0));

    // Walk-in donor fulfills n1 at the shelter while u1 hasn't picked up yet
    needsSvc.confirmReceipt("sh1", n1.needId(), 10).forEach(proj::apply);

    var pledgeAfterWalkIn = db.client().getItem(GetItemRequest.builder().tableName(runsT)
        .key(RunsKeys.pledge(n1.needId())).consistentRead(true).build()).item();
    assertEquals("FULFILLED", pledgeAfterWalkIn.get("status").s());
    assertEquals("0", pledgeAfterWalkIn.get("remaining").n());

    // A second volunteer CANNOT claim against the fulfilled need
    var ex = assertThrows(ApiError.class,
        () -> claimSvc.claim(new ClaimCommand(b2.bundleId(), n1.needId(), "u2", "org1", 0)));
    assertEquals(409, ex.status);
    assertEquals("NEED_FILLED", ex.code);

    // Volunteer u1 releases run1 -> must succeed without 409 or negative pledged/remaining!
    releaseSvc.release("u1", run1.runId());
    assertEquals("AVAILABLE", db.client().getItem(GetItemRequest.builder().tableName(runsT)
        .key(RunsKeys.alloc(b1.bundleId())).consistentRead(true).build()).item().get("status").s());
    assertTrue(boardSvc.listAvailable("org1").stream().anyMatch(b -> b1.bundleId().equals(b.get("bundleId"))));

    var pledgeAfterRelease = db.client().getItem(GetItemRequest.builder().tableName(runsT)
        .key(RunsKeys.pledge(n1.needId())).consistentRead(true).build()).item();
    assertEquals("0", pledgeAfterRelease.get("pledged").n());
    assertEquals("0", pledgeAfterRelease.get("remaining").n());

    assertTrue(reconSvc.reconcile(Instant.now()).integrityViolations().isEmpty());
  }

  @Test void midRouteWalkInAndSecondCancel_allowsMultiRedirectThenDelivery() {
    var b1 = invSvc.createBundle(new CreateBundleCommand("p1", "CP", "org1",
        List.of(new BundleLine("JACKET", "ADULT", 10)))).get(0);
    proj.apply(b1);

    var n1 = needsSvc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("JACKET", "ADULT", 10, "48H")))).get(0);
    var n2 = needsSvc.postNeeds(new PostNeedsCommand("sh2", "org1", "del",
        List.of(new NeedLine("JACKET", "ADULT", 15, "48H")))).get(0);
    var n3 = needsSvc.postNeeds(new PostNeedsCommand("sh3", "org1", "del",
        List.of(new NeedLine("JACKET", "ADULT", 20, "48H")))).get(0);
    proj.apply(n1); proj.apply(n2); proj.apply(n3);

    var run1 = claimSvc.claim(new ClaimCommand(b1.bundleId(), n1.needId(), "u1", "org1", 0));
    pickupSvc.pickup("lead1", "org1", true, run1.runId());

    // Shelter 1 fulfills via walk-in while u1 is en route -> u1 redirects to Shelter 2
    needsSvc.confirmReceipt("sh1", n1.needId(), 10).forEach(proj::apply);
    redirectSvc.redirect("u1", "org1", run1.runId(), n2.needId(), 0);

    // Shelter 2 ALSO cancels mid-route! Check enriched run surfaces CANCELLED status
    needsSvc.cancelNeed("sh2", n2.needId(), 1).forEach(proj::apply);
    var mine = mineSvc.listMine("u1");
    assertEquals("CANCELLED", mine.get(0).get("needStatus"));
    assertEquals("JACKET (ADULT) x10", mine.get(0).get("itemsSummary"));

    // Volunteer redirects a second time (REDIRECTED -> REDIRECTED) to Shelter 3, then delivers
    redirectSvc.redirect("u1", "org1", run1.runId(), n3.needId(), 0);
    deliverySvc.deliver("u1", run1.runId());

    var active = activeSvc.listActive("org1");
    assertTrue(active.isEmpty(), "delivered run drops off active board");
    assertTrue(reconSvc.reconcile(Instant.now()).integrityViolations().isEmpty());
  }

  @Test void outOfOrderReceiptsAndReducedNeedStayExact() {
    var b1 = invSvc.createBundle(new CreateBundleCommand("p1", "CP", "org1",
        List.of(new BundleLine("BLANKET", "ADULT", 10)))).get(0);
    proj.apply(b1);
    var n1 = needsSvc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 25, "48H")))).get(0);
    proj.apply(n1);

    claimSvc.claim(new ClaimCommand(b1.bundleId(), n1.needId(), "u1", "org1", 0));

    // Reduce requested below pledged (25 -> 8 while 10 pledged): remaining must clamp to 0 (no negative drift)
    needsSvc.updateNeed(new UpdateNeedCommand("sh1", n1.needId(), 8, 1)).forEach(proj::apply);
    var p = db.client().getItem(GetItemRequest.builder().tableName(runsT)
        .key(RunsKeys.pledge(n1.needId())).consistentRead(true).build()).item();
    assertEquals("0", p.get("remaining").n());
    assertTrue(reconSvc.reconcile(Instant.now()).integrityViolations().isEmpty());

    // Simulate out-of-order receipt projections: v4 (receivedTotal=12) arrives before v3 (receivedTotal=5)
    proj.apply(new NeedEventPayload(NeedEventPayload.RECEIVED, n1.needId(), "sh1", "org1", "BLANKET", 8, 7, 4, 12, "FULFILLED"));
    proj.apply(new NeedEventPayload(NeedEventPayload.RECEIVED, n1.needId(), "sh1", "org1", "BLANKET", 8, 5, 3, 5, "OPEN"));

    p = db.client().getItem(GetItemRequest.builder().tableName(runsT)
        .key(RunsKeys.pledge(n1.needId())).consistentRead(true).build()).item();
    assertEquals("12", p.get("received").n());
    assertEquals("0", p.get("remaining").n());
    assertEquals("FULFILLED", p.get("status").s());
    // Over-receive (12 > 8) must NOT trigger a false IntegrityViolation
    assertTrue(reconSvc.reconcile(Instant.now()).integrityViolations().isEmpty());
  }

  @Test void bundleBoardIncludesItemSummaryAndCode() {
    var b1 = invSvc.createBundle(new CreateBundleCommand("p1", "CP1", "org1", List.of(
        new BundleLine("BLANKET", "ADULT", 10),
        new BundleLine("JACKET", "CHILD", 5)))).get(0);
    proj.apply(b1);

    var list = boardSvc.listAvailable("org1");
    assertEquals(1, list.size());
    assertEquals("BLANKET (ADULT) x10, JACKET (CHILD) x5", list.get(0).get("itemsSummary"));
    assertNotNull(list.get(0).get("code"));
    assertEquals("BLANKET,JACKET", list.get(0).get("itemTypes"));
  }

  @Test void mismatchedBundleAndNeedRejectedOnClaimAndRedirect() {
    var jacketBundle = invSvc.createBundle(new CreateBundleCommand("p1", "CP", "org1",
        List.of(new BundleLine("JACKET", "ADULT", 10)))).get(0);
    proj.apply(jacketBundle);

    var blanketNeed = needsSvc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 10, "48H")))).get(0);
    var jacketNeed = needsSvc.postNeeds(new PostNeedsCommand("sh2", "org1", "del",
        List.of(new NeedLine("JACKET", "ADULT", 10, "48H")))).get(0);
    proj.apply(blanketNeed);
    proj.apply(jacketNeed);

    var claimErr = assertThrows(ApiError.class,
        () -> claimSvc.claim(new ClaimCommand(jacketBundle.bundleId(), blanketNeed.needId(), "u1", "org1", 0)));
    assertEquals(400, claimErr.status);
    assertEquals("ITEM_MISMATCH", claimErr.code);

    var run = claimSvc.claim(new ClaimCommand(jacketBundle.bundleId(), jacketNeed.needId(), "u1", "org1", 0));
    pickupSvc.pickup("lead1", "org1", true, run.runId());

    var redirectErr = assertThrows(ApiError.class,
        () -> redirectSvc.redirect("u1", "org1", run.runId(), blanketNeed.needId(), 0));
    assertEquals(400, redirectErr.status);
    assertEquals("ITEM_MISMATCH", redirectErr.code);
  }

  @Test void openNeedsBoardShowsClaimedVsUnclaimedForDuplicateShelterNeeds() {
    var jacketBundle = invSvc.createBundle(new CreateBundleCommand("p1", "CP", "org1",
        List.of(new BundleLine("JACKET", "ADULT", 10)))).get(0);
    proj.apply(jacketBundle);

    var n1 = needsSvc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("JACKET", "ADULT", 10, "48H")))).get(0);
    var n2 = needsSvc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("JACKET", "ADULT", 10, "48H")))).get(0);
    proj.apply(n1);
    proj.apply(n2);

    // Claim n1 -> n1 becomes pledged=10, unclaimed=0 while identical n2 remains unclaimed=10
    claimSvc.claim(new ClaimCommand(jacketBundle.bundleId(), n1.needId(), "u1", "org1", 0));

    var openSvc = new org.blanketrun.needs.NeedsOpenQueryService(db.client(), needsT, runsT);
    var open = openSvc.listOpen("org1", "del");
    assertEquals(2, open.size());
    var r1 = open.stream().filter(m -> n1.needId().equals(m.get("needId"))).findFirst().orElseThrow();
    var r2 = open.stream().filter(m -> n2.needId().equals(m.get("needId"))).findFirst().orElseThrow();
    assertEquals(10, r1.get("pledged"));
    assertEquals(0, r1.get("unclaimed"));
    assertEquals(0, r2.get("pledged"));
    assertEquals(10, r2.get("unclaimed"));
  }

  @Test void deliverToCancelledNeedIsBlocked409_untilRedirected() {
    var jacketBundle = invSvc.createBundle(new CreateBundleCommand("p1", "CP", "org1",
        List.of(new BundleLine("JACKET", "ADULT", 10)))).get(0);
    proj.apply(jacketBundle);

    var n1 = needsSvc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("JACKET", "ADULT", 10, "48H")))).get(0);
    var n2 = needsSvc.postNeeds(new PostNeedsCommand("sh2", "org1", "del",
        List.of(new NeedLine("JACKET", "ADULT", 10, "48H")))).get(0);
    proj.apply(n1);
    proj.apply(n2);

    var run = claimSvc.claim(new ClaimCommand(jacketBundle.bundleId(), n1.needId(), "u1", "org1", 0));
    pickupSvc.pickup("lead1", "org1", true, run.runId());
    needsSvc.cancelNeed("sh1", n1.needId(), 1).forEach(proj::apply);

    var err = assertThrows(ApiError.class, () -> deliverySvc.deliver("u1", run.runId()));
    assertEquals(409, err.status);
    assertEquals("NEED_CANCELLED", err.code);

    redirectSvc.redirect("u1", "org1", run.runId(), n2.needId(), 0);
    deliverySvc.deliver("u1", run.runId());
    assertEquals("DELIVERED", db.client().getItem(GetItemRequest.builder().tableName(runsT)
        .key(RunsKeys.run(run.runId())).consistentRead(true).build()).item().get("state").s());
  }

  @Test void returnPickedUpBundleAfterCancelOrWalkIn_restoresBoardAndAllowsReclaim() {
    var b1 = invSvc.createBundle(new CreateBundleCommand("p1", "CP", "org1",
        List.of(new BundleLine("BLANKET", "ADULT", 10)))).get(0);
    proj.apply(b1);

    var n1 = needsSvc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 10, "48H")))).get(0);
    proj.apply(n1);

    // Volunteer u1 claims & picks up b1, then sh1 cancels (no other open blanket need yet)
    var r1 = claimSvc.claim(new ClaimCommand(b1.bundleId(), n1.needId(), "u1", "org1", 0));
    pickupSvc.pickup("lead1", "org1", true, r1.runId());
    needsSvc.cancelNeed("sh1", n1.needId(), 1).forEach(proj::apply);

    // Lead confirms physical return of b1 back to collection point
    returnSvc.returnToPoint("org1", r1.runId());
    assertEquals("RETURNED", db.client().getItem(GetItemRequest.builder().tableName(runsT)
        .key(RunsKeys.run(r1.runId())).consistentRead(true).build()).item().get("state").s());
    assertEquals("0", db.client().getItem(GetItemRequest.builder().tableName(runsT)
        .key(RunsKeys.vol("u1")).consistentRead(true).build()).item().get("activeClaims").n());
    assertTrue(boardSvc.listAvailable("org1").stream().anyMatch(b -> b1.bundleId().equals(b.get("bundleId"))),
        "returned bundle must reappear on available board");
    assertTrue(activeSvc.listActive("org1").isEmpty(), "returned run drops off active queue");
    assertTrue(reconSvc.reconcile(Instant.now()).integrityViolations().isEmpty());

    // Later, sh2 posts an open BLANKET need and volunteer u2 claims the returned bundle & delivers it
    var n2 = needsSvc.postNeeds(new PostNeedsCommand("sh2", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 10, "48H")))).get(0);
    proj.apply(n2);
    var r2 = claimSvc.claim(new ClaimCommand(b1.bundleId(), n2.needId(), "u2", "org1", 0));
    pickupSvc.pickup("lead1", "org1", true, r2.runId());
    deliverySvc.deliver("u2", r2.runId());
    assertEquals("DELIVERED", db.client().getItem(GetItemRequest.builder().tableName(runsT)
        .key(RunsKeys.run(r2.runId())).consistentRead(true).build()).item().get("state").s());
    assertTrue(reconSvc.reconcile(Instant.now()).integrityViolations().isEmpty());
  }
}
