package org.blanketrun.runs;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class RedirectLambdaTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table; RedirectLambda lambda;
  @BeforeEach void fresh() {
    table = "rl_" + System.nanoTime(); db.createTable(table);
    put(Map.of("PK", s("PLEDGE#n1"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
        "requested", n(25), "pledged", n(10), "received", n(0), "remaining", n(15), "version", n(1)));
    put(Map.of("PK", s("PLEDGE#n2"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
        "requested", n(30), "pledged", n(0), "received", n(0), "remaining", n(30), "version", n(1)));
    put(Map.ofEntries(Map.entry("PK", s("RUN#r1")), Map.entry("SK", s("META")), Map.entry("state", s("PICKED_UP")),
        Map.entry("bundleId", s("b1")), Map.entry("needId", s("n1")), Map.entry("volunteerId", s("u1")),
        Map.entry("orgId", s("org1")), Map.entry("qty", n(10)), Map.entry("version", n(1)),
        Map.entry("GSI2PK", s("NEED#n1")), Map.entry("GSI2SK", s("PICKED_UP"))));
    lambda = new RedirectLambda(new RedirectService(db.client(), table));
  }
  void put(Map<String,AttributeValue> item) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(item)).build());
  }
  static APIGatewayProxyRequestEvent req(Map<String,Object> claims, String runId, String body) {
    var ctx = new APIGatewayProxyRequestEvent.ProxyRequestContext();
    ctx.setAuthorizer(Map.of("claims", claims));
    return new APIGatewayProxyRequestEvent().withRequestContext(ctx)
        .withPathParameters(Map.of("runId", runId)).withBody(body);
  }

  @Test void ownerRedirects200() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "u1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "VOLUNTEER"),
        "r1", "{\"newNeedId\":\"n2\",\"qtyMin\":0}"), null);
    assertEquals(200, r.getStatusCode());
    assertTrue(r.getBody().contains("REDIRECTED"));
  }

  @Test void nonOwner403() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "u2", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "VOLUNTEER"),
        "r1", "{\"newNeedId\":\"n2\",\"qtyMin\":0}"), null);
    assertEquals(403, r.getStatusCode());
  }
}
