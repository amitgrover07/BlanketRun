package org.blanketrun.runs;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class RedirectServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  @BeforeEach void fresh() {
    table = "redir_" + System.nanoTime();
    db.createTable(table);
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("ALLOC#b1"), "SK", s("META"), "status", s("CLAIMED"), "orgId", s("org1"),
      "qtyTotal", n(10), "version", n(1)))).build());
    pledge("n1", 10, 15);   // already pledged 10, remaining 15
    pledge("n2", 0, 30);
    db.client().putItem(PutItemRequest.builder().tableName(table).item(Map.ofEntries(
      Map.entry("PK", s("RUN#r1")), Map.entry("SK", s("META")), Map.entry("state", s("PICKED_UP")),
      Map.entry("bundleId", s("b1")), Map.entry("needId", s("n1")), Map.entry("volunteerId", s("u1")),
      Map.entry("orgId", s("org1")), Map.entry("qty", n(10)), Map.entry("version", n(1)),
      Map.entry("GSI2PK", s("NEED#n1")), Map.entry("GSI2SK", s("PICKED_UP")))).build());
  }
  void pledge(String id, int pledged, int remaining) { pledge(id, pledged, remaining, "org1", "OPEN"); }
  void pledge(String id, int pledged, int remaining, String org, String status) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("PLEDGE#"+id), "SK", s("META"), "status", s(status), "orgId", s(org),
      "requested", n(remaining + pledged), "pledged", n(pledged), "received", n(0),
      "remaining", n(remaining), "version", n(1)))).build());
  }
  Map<String,AttributeValue> get(Map<String,AttributeValue> k) {
    return db.client().getItem(GetItemRequest.builder().tableName(table).key(k).consistentRead(true).build()).item();
  }

  RedirectService svc() { return new RedirectService(db.client(), table); }

  @Test void redirectMovesPledgeToNewNeed() {
    svc().redirect("u1", "org1", "r1", "n2", 0);
    assertEquals("0", get(RunsKeys.pledge("n1")).get("pledged").n());
    assertEquals("25", get(RunsKeys.pledge("n1")).get("remaining").n());   // 15 + 10 restored
    assertEquals("10", get(RunsKeys.pledge("n2")).get("pledged").n());
    assertEquals("20", get(RunsKeys.pledge("n2")).get("remaining").n());   // 30 - 10
    var run = get(RunsKeys.run("r1"));
    assertEquals("n2", run.get("needId").s());
    assertEquals("REDIRECTED", run.get("state").s());
    assertEquals("2", run.get("version").n());                              // version bumped
  }

  @Test void nonOwnerIsForbidden() {
    var ex = assertThrows(ApiError.class, () -> svc().redirect("u2", "org1", "r1", "n2", 0));  // not the run's volunteer
    assertEquals(403, ex.status);
    assertEquals("n1", get(RunsKeys.run("r1")).get("needId").s());          // unchanged
    assertEquals("0", get(RunsKeys.pledge("n2")).get("pledged").n());       // no pledge moved
  }

  @Test void wrongActorOrgIsForbidden() {
    var ex = assertThrows(ApiError.class, () -> svc().redirect("u1", "org2", "r1", "n2", 0));
    assertEquals(403, ex.status);
  }

  @Test void partialRedirectRejected() {
    var ex = assertThrows(ApiError.class, () -> svc().redirect("u1", "org1", "r1", "n2", 4));  // run carries 10
    assertEquals(400, ex.status);
  }

  @Test void crossOrgTargetIs409() {
    pledge("n3", 0, 30, "org2", "OPEN");
    var ex = assertThrows(ApiError.class, () -> svc().redirect("u1", "org1", "r1", "n3", 0));
    assertEquals(409, ex.status);
    assertEquals("n1", get(RunsKeys.run("r1")).get("needId").s());   // unchanged
  }

  @Test void targetWithoutRoomIs409() {
    pledge("n4", 0, 5, "org1", "OPEN");   // only 5 remaining, run carries 10
    var ex = assertThrows(ApiError.class, () -> svc().redirect("u1", "org1", "r1", "n4", 0));
    assertEquals(409, ex.status);
  }
}
