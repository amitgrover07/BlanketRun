package org.blanketrun.runs;

import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.time.Instant;
import java.util.*;

import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class RunQueryServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  RunQueryService svc;
  @BeforeEach void fresh() {
    table = "runq_" + System.nanoTime();
    db.createTable(table);
    svc = new RunQueryService(db.client(), table);
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.ofEntries(
        Map.entry("PK", s("RUN#r1")), Map.entry("SK", s("META")), Map.entry("state", s("CLAIMED")),
        Map.entry("orgId", s("org1")), Map.entry("cityId", s("del")), Map.entry("volunteerId", s("u1")),
        Map.entry("bundleId", s("b1")), Map.entry("needId", s("n1")), Map.entry("qty", n(10)),
        Map.entry("leaseExpiresAt", s(Instant.parse("2026-01-01T00:00:00Z").toString())),
        Map.entry("pickupCodeHash", s("SECRET_HASH")), Map.entry("createdAt", s("2025-12-31T00:00:00Z")),
        Map.entry("updatedAt", s("2025-12-31T00:00:00Z")), Map.entry("version", n(1)),
        Map.entry("lastEvent", s("RunClaimed")), Map.entry("lastEventData", s("{...}")),
        Map.entry("GSI1PK", s("VOL#u1"))))).build());
  }

  @Test void ownerVolunteerSeesSafeFields() {
    var run = svc.get("r1", "org1", "u1", false);   // caller is the owning volunteer
    assertNotNull(run);
    assertEquals("CLAIMED", run.get("state"));
    assertEquals("b1", run.get("bundleId"));
    assertEquals(10, run.get("qty"));
    assertEquals(1, run.get("version"));
    assertEquals("r1", run.get("runId"));
  }

  @Test void neverLeaksSecretOrInternalFields() {
    var run = svc.get("r1", "org1", "u1", false);
    assertFalse(run.containsKey("pickupCodeHash"), "pickup code hash must never be returned");
    assertFalse(run.containsKey("lastEventData"));
    assertFalse(run.containsKey("lastEvent"));
    assertFalse(run.containsKey("GSI1PK"));
  }

  @Test void hidesRunsFromAnotherOrg() {
    assertNull(svc.get("r1", "other-org", "u1", true), "cross-tenant read returns not-found, not 403");
  }

  @Test void nonOwnerVolunteerCannotReadAnothersRun() {
    assertNull(svc.get("r1", "org1", "u2", false), "intra-org IDOR: other volunteer reads not-found");
  }

  @Test void leadOrAdminCanReadAnyInOrgRun() {
    assertNotNull(svc.get("r1", "org1", "lead-sub", true), "privileged caller reads any in-org run");
  }

  @Test void missingRunReturnsNull() {
    assertNull(svc.get("nope", "org1", "u1", false));
  }
}
