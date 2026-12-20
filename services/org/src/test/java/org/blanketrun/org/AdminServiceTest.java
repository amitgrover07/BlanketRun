package org.blanketrun.org;

import org.blanketrun.common.ApiError;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

import java.util.Map;

import static org.blanketrun.common.Av.n;
import static org.blanketrun.common.Av.s;
import static org.junit.jupiter.api.Assertions.*;

/** Admin provisioning writes the registry copies the services read, create-only and org-scoped. */
class AdminServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String needs, inv, runs;
  AdminService svc;
  @BeforeEach void fresh() {
    long t = System.nanoTime();
    needs = "needs_" + t; inv = "inv_" + t; runs = "runs_" + t;
    db.createTable(needs); db.createTable(inv); db.createTable(runs);
    svc = new AdminService(db.client(), needs, inv, runs);
  }

  Map<String, AttributeValue> get(String table, String pk) {
    return db.client().getItem(GetItemRequest.builder().tableName(table)
        .key(Map.of("PK", s(pk), "SK", s("META"))).consistentRead(true).build()).item();
  }

  @Test void createsRegistryCopiesServicesCanRead() {
    svc.createShelter("org1", "del", "SH9", "Night Shelter", "WOMEN");
    svc.createPoint("org1", "del", "P9", "Hub North", "PN");
    svc.createVolunteerRecord("org1", "sub-123", 5);

    assertEquals("org1", get(needs, "SHELTER#SH9").get("orgId").s());   // NeedsService.shelterOrg reads this
    assertEquals("org1", get(inv, "POINT#P9").get("orgId").s());        // InventoryService point guard
    var vol = get(runs, "VOL#sub-123");
    assertEquals("0", vol.get("activeClaims").n());                      // ClaimService limit check
    assertEquals("5", vol.get("maxClaims").n());
  }

  @Test void createIsCreateOnly() {
    svc.createShelter("org1", "del", "SH9", "First", "GENERAL");
    var e = assertThrows(ApiError.class, () -> svc.createShelter("org2", "del", "SH9", "Hijack", "GENERAL"));
    assertEquals(409, e.status);
    assertEquals("org1", get(needs, "SHELTER#SH9").get("orgId").s());   // original untouched
  }

  @Test void shelterOrgGuardsCrossTenantBinding() {
    svc.createShelter("org1", "del", "SH1", "Owned", "GENERAL");
    assertEquals("org1", svc.shelterOrg("SH1"));   // caller's own org -> allowed
    assertNull(svc.shelterOrg("SH1-missing"));     // unknown shelter -> reject
    // a shelter owned by another tenant returns that tenant's org, not the caller's, so the
    // AdminLambda orgId equality check fails and the SHELTER binding is rejected.
    svc.createShelter("org2", "del", "SH2", "Other tenant", "GENERAL");
    assertEquals("org2", svc.shelterOrg("SH2"));
    assertNotEquals("org1", svc.shelterOrg("SH2"));
  }

  @Test void listsAreScopedToOrg() {
    svc.createShelter("org1", "del", "SH1", "A", "GENERAL");
    svc.createShelter("org1", "del", "SH2", "B", "GENERAL");
    svc.createShelter("org2", "del", "SH3", "C", "GENERAL");
    assertEquals(2, svc.listShelters("org1").size());
    assertEquals(1, svc.listShelters("org2").size());
  }

  @Test void upsertVolunteerPreservesActiveClaimsAndRejectsCrossOrg() {
    svc.upsertVolunteerRecord("org1", "sub-v1", 4, "v1@example.com");
    assertEquals("4", get(runs, "VOL#sub-v1").get("maxClaims").n());
    assertEquals("0", get(runs, "VOL#sub-v1").get("activeClaims").n());

    // Simulate an active claim, then upsert maxClaims -> activeClaims must stay 1
    db.client().updateItem(UpdateItemRequest.builder().tableName(runs)
        .key(Map.of("PK", s("VOL#sub-v1"), "SK", s("META")))
        .updateExpression("SET activeClaims = :a")
        .expressionAttributeValues(Map.of(":a", n(1)))
        .build());
    svc.upsertVolunteerRecord("org1", "sub-v1", 7, "v1@example.com");
    var vol = get(runs, "VOL#sub-v1");
    assertEquals("7", vol.get("maxClaims").n());
    assertEquals("1", vol.get("activeClaims").n());

    var err = assertThrows(ApiError.class, () -> svc.upsertVolunteerRecord("org2", "sub-v1", 2, "x@example.com"));
    assertEquals(403, err.status);
  }

  @Test void deleteVolunteerIfIdleRespectsActiveClaimsAndOrg() {
    svc.createVolunteerRecord("org1", "sub-idle", 3, "idle@example.com");
    assertFalse(svc.deleteVolunteerIfIdle("sub-idle", "org2"));
    assertFalse(get(runs, "VOL#sub-idle").isEmpty());
    assertTrue(svc.deleteVolunteerIfIdle("sub-idle", "org1"));
    assertTrue(get(runs, "VOL#sub-idle").isEmpty());

    svc.createVolunteerRecord("org1", "sub-busy", 3, "busy@example.com");
    db.client().updateItem(UpdateItemRequest.builder().tableName(runs)
        .key(Map.of("PK", s("VOL#sub-busy"), "SK", s("META")))
        .updateExpression("SET activeClaims = :a")
        .expressionAttributeValues(Map.of(":a", n(2)))
        .build());
    assertFalse(svc.deleteVolunteerIfIdle("sub-busy", "org1"));
    assertFalse(get(runs, "VOL#sub-busy").isEmpty());
  }

  @Test void syncActiveClaimsRecountsActualActiveRunsAndListsStats() {
    svc.createVolunteerRecord("org1", "sub-sync", 3, "sync@example.com");
    // Simulate stale activeClaims = 3 with 1 real CLAIMED run on GSI1
    db.client().updateItem(UpdateItemRequest.builder().tableName(runs)
        .key(Map.of("PK", s("VOL#sub-sync"), "SK", s("META")))
        .updateExpression("SET activeClaims = :a")
        .expressionAttributeValues(Map.of(":a", n(3)))
        .build());
    db.client().putItem(PutItemRequest.builder().tableName(runs)
        .item(Map.of(
            "PK", s("RUN#r1"), "SK", s("META"),
            "orgId", s("org1"), "state", s("CLAIMED"),
            "GSI1PK", s("VOL#sub-sync"), "GSI1SK", s("CLAIMED#2026-12-20T00:00:00Z")))
        .build());

    var statsBefore = svc.listVolunteerStats("org1");
    assertEquals(new AdminService.VolStats(3, 3), statsBefore.get("sub-sync"));

    var synced = svc.upsertVolunteerRecord("org1", "sub-sync", 5, "sync@example.com", true);
    assertEquals(new AdminService.VolStats(1, 5), synced);
    assertEquals("1", get(runs, "VOL#sub-sync").get("activeClaims").n());
    assertEquals("5", get(runs, "VOL#sub-sync").get("maxClaims").n());
  }
}
