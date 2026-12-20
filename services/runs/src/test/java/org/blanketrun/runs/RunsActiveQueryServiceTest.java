package org.blanketrun.runs;

import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

/** GET /runs/active: only in-flight runs in the caller's org. */
class RunsActiveQueryServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  RunsActiveQueryService q;
  @BeforeEach void fresh() {
    table = "active_" + System.nanoTime();
    db.createTable(table);
    q = new RunsActiveQueryService(db.client(), table);
  }

  void run(String id, String org, String state, String created) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(Map.of(
      "PK", s("RUN#" + id), "SK", s("META"), "orgId", s(org), "state", s(state),
      "needId", s("n-" + id), "qty", n(5), "createdAt", s(created)))).build());
  }

  @Test void returnsOnlyActiveInOrgNewestFirst() {
    run("a", "org1", "CLAIMED", "2026-01-01T10:00:00Z");
    run("b", "org1", "PICKED_UP", "2026-01-01T12:00:00Z");
    run("c", "org1", "DELIVERED", "2026-01-01T13:00:00Z");   // terminal -> excluded
    run("d", "org2", "CLAIMED", "2026-01-01T11:00:00Z");     // other org -> excluded

    var active = q.listActive("org1");
    assertEquals(2, active.size());
    assertEquals("b", active.get(0).get("runId"));   // newest first
    assertEquals("a", active.get(1).get("runId"));
    assertEquals(List.of("b", "a"), active.stream().map(r -> r.get("runId")).toList());
  }
}
