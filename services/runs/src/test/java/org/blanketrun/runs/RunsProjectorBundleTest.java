package org.blanketrun.runs;
import org.blanketrun.common.BundleEventPayload;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class RunsProjectorBundleTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  RunsProjector proj;
  @BeforeEach void fresh() {
    table = "projb_" + System.nanoTime();
    db.createTable(table);
    proj = new RunsProjector(db.client(), table);
  }
  Map<String,AttributeValue> alloc(String bundleId) {
    return db.client().getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.alloc(bundleId)).consistentRead(true).build()).item();
  }
  static BundleEventPayload created() {
    return new BundleEventPayload(BundleEventPayload.CREATED, "b1", "org1", "p1", 10, 1);
  }

  @Test void createdMakesAvailableAlloc() {
    proj.apply(created());
    var a = alloc("b1");
    assertEquals("AVAILABLE", a.get("status").s());
    assertEquals("org1", a.get("orgId").s());
    assertEquals("p1", a.get("pointId").s());
    assertEquals("10", a.get("qtyTotal").n());
    assertEquals("1", a.get("bundleVersion").n());
  }

  @Test void createdIsIdempotent() {
    proj.apply(created());
    proj.apply(created());   // no overwrite / throw
    assertEquals("10", alloc("b1").get("qtyTotal").n());
  }

  @Test void adjustedUpdatesQtyWhenNewerAndIgnoresStale() {
    proj.apply(created());
    proj.apply(new BundleEventPayload(BundleEventPayload.ADJUSTED, "b1", "org1", "p1", 8, 2));
    assertEquals("8", alloc("b1").get("qtyTotal").n());
    proj.apply(new BundleEventPayload(BundleEventPayload.ADJUSTED, "b1", "org1", "p1", 99, 1)); // stale
    assertEquals("8", alloc("b1").get("qtyTotal").n());
  }

  @Test void voidedSetsVoidWhenAvailable() {
    proj.apply(created());
    proj.apply(new BundleEventPayload(BundleEventPayload.VOIDED, "b1", "org1", "p1", 10, 2));
    assertEquals("VOID", alloc("b1").get("status").s());
  }

  @Test void voidedIsNoOpWhenClaimed() {
    // Seed an already-CLAIMED ALLOC directly; a void must not disturb an in-flight run.
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("ALLOC#b2"), "SK", s("META"), "status", s("CLAIMED"),
      "orgId", s("org1"), "pointId", s("p1"), "qtyTotal", n(10),
      "version", n(1), "bundleVersion", n(1)))).build());
    proj.apply(new BundleEventPayload(BundleEventPayload.VOIDED, "b2", "org1", "p1", 10, 2));
    assertEquals("CLAIMED", alloc("b2").get("status").s());   // untouched
  }
}
