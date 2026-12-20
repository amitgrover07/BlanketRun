package org.blanketrun.org;

import org.blanketrun.common.ApiError;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;

import java.util.Map;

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
}
