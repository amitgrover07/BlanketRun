package org.blanketrun.runs;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class LifecycleHandlersTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  @BeforeEach void fresh() {
    table = "lh_" + System.nanoTime(); db.createTable(table);
    put(Map.of("PK", s("ALLOC#b1"), "SK", s("META"), "status", s("AVAILABLE"),
        "orgId", s("org1"), "qtyTotal", n(10), "version", n(1)));
    put(Map.of("PK", s("PLEDGE#n1"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
        "requested", n(25), "pledged", n(0), "received", n(0), "remaining", n(25), "version", n(1)));
    put(Map.of("PK", s("VOL#u1"), "SK", s("META"), "activeClaims", n(0), "maxClaims", n(2), "orgId", s("org1")));
  }
  void put(Map<String,AttributeValue> item) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(item)).build());
  }
  static APIGatewayProxyRequestEvent req(String group, String runId) {
    var ctx = new APIGatewayProxyRequestEvent.ProxyRequestContext();
    ctx.setAuthorizer(Map.of("claims", Map.of("sub", "u1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", group)));
    return new APIGatewayProxyRequestEvent().withRequestContext(ctx).withPathParameters(Map.of("runId", runId));
  }
  String claim() {
    return new ClaimService(db.client(), table, 60, new NoopLeaseScheduler())
        .claim(new ClaimCommand("b1", "n1", "u1", "org1", 0)).runId();
  }

  @Test void pickupThenDeliverOverHttp() {
    String runId = claim();
    assertEquals(200, new PickupLambda(new PickupService(db.client(), table))
        .handleRequest(req("LEAD", runId), null).getStatusCode());   // lead confirms handover
    var d = new DeliveryLambda(new DeliveryService(db.client(), table)).handleRequest(req("VOLUNTEER", runId), null);
    assertEquals(200, d.getStatusCode());
    assertTrue(d.getBody().contains("DELIVERED"));
  }

  @Test void releaseOverHttp() {
    String runId = claim();
    var r = new ReleaseLambda(new ReleaseService(db.client(), table)).handleRequest(req("VOLUNTEER", runId), null);
    assertEquals(200, r.getStatusCode());
    assertTrue(r.getBody().contains("RELEASED"));
  }

  @Test void pickupByVolunteer403_leadOnly() {
    String runId = claim();
    assertEquals(403, new PickupLambda(new PickupService(db.client(), table))
        .handleRequest(req("VOLUNTEER", runId), null).getStatusCode());   // LEAD-only until code verification
  }

  @Test void returnToPointByLeadRestoresBundle_andRejectsVolunteerOrClaimed() {
    String runId = claim();
    var retLambda = new ReturnLambda(new ReturnService(db.client(), table));
    assertEquals(403, retLambda.handleRequest(req("VOLUNTEER", runId), null).getStatusCode());
    assertEquals(409, retLambda.handleRequest(req("LEAD", runId), null).getStatusCode());   // not picked up yet

    new PickupLambda(new PickupService(db.client(), table)).handleRequest(req("LEAD", runId), null);
    var res = retLambda.handleRequest(req("LEAD", runId), null);
    assertEquals(200, res.getStatusCode());
    assertTrue(res.getBody().contains("RETURNED"));
    assertEquals("AVAILABLE", db.client().getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.alloc("b1")).consistentRead(true).build()).item().get("status").s());
    assertEquals("0", db.client().getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.vol("u1")).consistentRead(true).build()).item().get("activeClaims").n());
  }
}
