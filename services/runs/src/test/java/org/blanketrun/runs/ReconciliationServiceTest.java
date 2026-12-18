package org.blanketrun.runs;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.time.Instant;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class ReconciliationServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  @BeforeEach void fresh() {
    table = "recon_" + System.nanoTime();
    db.createTable(table);
  }
  void put(Map<String,AttributeValue> item) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(item)).build());
  }
  Map<String,AttributeValue> get(Map<String,AttributeValue> k) {
    return db.client().getItem(GetItemRequest.builder().tableName(table).key(k).consistentRead(true).build()).item();
  }
  void seedClaim(String bundle, String need, String vol, String run, String leaseIso) {
    put(Map.of("PK", s("ALLOC#"+bundle), "SK", s("META"), "status", s("CLAIMED"), "orgId", s("org1"),
        "qtyTotal", n(10), "runId", s(run), "version", n(1)));
    put(Map.of("PK", s("PLEDGE#"+need), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
        "requested", n(25), "pledged", n(10), "received", n(0), "remaining", n(15), "version", n(1)));
    put(Map.of("PK", s("VOL#"+vol), "SK", s("META"), "activeClaims", n(1), "maxClaims", n(2), "orgId", s("org1")));
    put(Map.ofEntries(Map.entry("PK", s("RUN#"+run)), Map.entry("SK", s("META")), Map.entry("state", s("CLAIMED")),
        Map.entry("bundleId", s(bundle)), Map.entry("needId", s(need)), Map.entry("volunteerId", s(vol)),
        Map.entry("orgId", s("org1")), Map.entry("qty", n(10)), Map.entry("leaseExpiresAt", s(leaseIso)),
        Map.entry("version", n(1)),
        Map.entry("GSI2PK", s("NEED#"+need)), Map.entry("GSI2SK", s("CLAIMED"))));
  }

  @Test void expiresOverdueLease() {
    seedClaim("b1", "n1", "u1", "r1", Instant.now().minusSeconds(60).toString());  // lease in the past
    var report = new ReconciliationService(db.client(), table, new ExpireService(db.client(), table))
        .reconcile(Instant.now());
    assertEquals(1, report.expired());
    assertEquals("AVAILABLE", get(RunsKeys.alloc("b1")).get("status").s());
    assertEquals("25", get(RunsKeys.pledge("n1")).get("remaining").n());  // pledge restored
  }

  @Test void leavesFreshLeaseAlone() {
    seedClaim("b1", "n1", "u1", "r1", Instant.now().plusSeconds(3600).toString());  // still valid
    var report = new ReconciliationService(db.client(), table, new ExpireService(db.client(), table))
        .reconcile(Instant.now());
    assertEquals(0, report.expired());
    assertEquals("CLAIMED", get(RunsKeys.alloc("b1")).get("status").s());
  }

  @Test void flagsPledgeArithmeticDrift() {
    // remaining (5) != requested(25) - pledged(10) - received(0) = 15  -> drift
    put(Map.of("PK", s("PLEDGE#nx"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
        "requested", n(25), "pledged", n(10), "received", n(0), "remaining", n(5), "version", n(1)));
    var report = new ReconciliationService(db.client(), table, new ExpireService(db.client(), table))
        .reconcile(Instant.now());
    assertTrue(report.integrityViolations().contains("PLEDGE#nx"));
  }

  @Test void flagsDoubleActiveOnSameBundle() {
    seedClaim("b1", "n1", "u1", "r1", Instant.now().plusSeconds(3600).toString());
    // a second active run illegally pointing at the same bundle
    put(Map.ofEntries(Map.entry("PK", s("RUN#r2")), Map.entry("SK", s("META")), Map.entry("state", s("PICKED_UP")),
        Map.entry("bundleId", s("b1")), Map.entry("needId", s("n1")), Map.entry("volunteerId", s("u2")),
        Map.entry("orgId", s("org1")), Map.entry("qty", n(10)), Map.entry("leaseExpiresAt", s(Instant.now().plusSeconds(3600).toString())),
        Map.entry("GSI2PK", s("NEED#n1")), Map.entry("GSI2SK", s("PICKED_UP"))));
    var report = new ReconciliationService(db.client(), table, new ExpireService(db.client(), table))
        .reconcile(Instant.now());
    assertTrue(report.integrityViolations().contains("b1"));
  }
}
