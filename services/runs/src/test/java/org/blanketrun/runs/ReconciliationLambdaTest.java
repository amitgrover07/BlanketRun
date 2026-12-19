package org.blanketrun.runs;

import com.amazonaws.services.lambda.runtime.events.ScheduledEvent;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.time.Instant;
import java.util.*;

import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

/** Thin HTTP/glue coverage over {@link ReconciliationService} (whose logic is tested separately). */
class ReconciliationLambdaTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  @BeforeEach void fresh() { table = "reconl_" + System.nanoTime(); db.createTable(table); }

  private ReconciliationLambda lambda() {
    return new ReconciliationLambda(new ReconciliationService(db.client(), table, new ExpireService(db.client(), table)));
  }

  @Test void emptyTableReportsNothing() {
    assertEquals("expired=0 violations=0 failed=0", lambda().handleRequest(new ScheduledEvent(), null));
  }

  @Test void expiresOverdueLeaseAndReportsIt() {
    put(Map.of("PK", s("ALLOC#b1"), "SK", s("META"), "status", s("CLAIMED"), "orgId", s("org1"),
        "qtyTotal", n(10), "runId", s("r1"), "version", n(1)));
    put(Map.of("PK", s("PLEDGE#n1"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
        "requested", n(25), "pledged", n(10), "received", n(0), "remaining", n(15), "version", n(1)));
    put(Map.of("PK", s("VOL#u1"), "SK", s("META"), "activeClaims", n(1), "maxClaims", n(2), "orgId", s("org1")));
    put(Map.ofEntries(Map.entry("PK", s("RUN#r1")), Map.entry("SK", s("META")), Map.entry("state", s("CLAIMED")),
        Map.entry("bundleId", s("b1")), Map.entry("needId", s("n1")), Map.entry("volunteerId", s("u1")),
        Map.entry("orgId", s("org1")), Map.entry("qty", n(10)),
        Map.entry("leaseExpiresAt", s(Instant.now().minusSeconds(60).toString())), Map.entry("version", n(1)),
        Map.entry("GSI2PK", s("NEED#n1")), Map.entry("GSI2SK", s("CLAIMED"))));

    assertEquals("expired=1 violations=0 failed=0", lambda().handleRequest(new ScheduledEvent(), null));
  }

  @Test void oneInconsistentRunIsIsolatedAndHealthyRunStillExpires() {
    // Healthy overdue run r1 -> expires normally.
    put(Map.of("PK", s("ALLOC#b1"), "SK", s("META"), "status", s("CLAIMED"), "orgId", s("org1"),
        "qtyTotal", n(10), "runId", s("r1"), "version", n(1)));
    put(Map.of("PK", s("PLEDGE#n1"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
        "requested", n(25), "pledged", n(10), "received", n(0), "remaining", n(15), "version", n(1)));
    put(Map.of("PK", s("VOL#u1"), "SK", s("META"), "activeClaims", n(1), "maxClaims", n(2), "orgId", s("org1")));
    put(overdueRun("r1", "b1", "n1", "u1"));

    // Inconsistent run r2: its ALLOC points at a DIFFERENT run, so the expiry transaction cancels on
    // the ALLOC condition (not the RUN-state one) -> ExpireService rethrows -> recon records it failed.
    put(Map.of("PK", s("ALLOC#b2"), "SK", s("META"), "status", s("CLAIMED"), "orgId", s("org1"),
        "qtyTotal", n(10), "runId", s("SOMEONE_ELSE"), "version", n(1)));
    put(Map.of("PK", s("PLEDGE#n2"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
        "requested", n(25), "pledged", n(10), "received", n(0), "remaining", n(15), "version", n(1)));
    put(Map.of("PK", s("VOL#u2"), "SK", s("META"), "activeClaims", n(1), "maxClaims", n(2), "orgId", s("org1")));
    put(overdueRun("r2", "b2", "n2", "u2"));

    assertEquals("expired=1 violations=0 failed=1", lambda().handleRequest(new ScheduledEvent(), null));
  }

  private Map<String, AttributeValue> overdueRun(String run, String bundle, String need, String vol) {
    return Map.ofEntries(Map.entry("PK", s("RUN#" + run)), Map.entry("SK", s("META")),
        Map.entry("state", s("CLAIMED")), Map.entry("bundleId", s(bundle)), Map.entry("needId", s(need)),
        Map.entry("volunteerId", s(vol)), Map.entry("orgId", s("org1")), Map.entry("qty", n(10)),
        Map.entry("leaseExpiresAt", s(Instant.now().minusSeconds(60).toString())), Map.entry("version", n(1)),
        Map.entry("GSI2PK", s("NEED#" + need)), Map.entry("GSI2SK", s("CLAIMED")));
  }

  private void put(Map<String, AttributeValue> item) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(item)).build());
  }
}
