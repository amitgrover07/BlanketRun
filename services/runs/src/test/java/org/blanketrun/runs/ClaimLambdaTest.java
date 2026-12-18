package org.blanketrun.runs;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class ClaimLambdaTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  ClaimLambda lambda;
  @BeforeEach void fresh() {
    table = "api_" + System.nanoTime();
    db.createTable(table);
    put(Map.of("PK", s("ALLOC#b1"), "SK", s("META"), "status", s("AVAILABLE"),
        "orgId", s("org1"), "qtyTotal", n(10), "version", n(1)));
    put(Map.of("PK", s("PLEDGE#n1"), "SK", s("META"), "status", s("OPEN"), "orgId", s("org1"),
        "requested", n(25), "pledged", n(0), "received", n(0), "remaining", n(25), "version", n(1)));
    put(Map.of("PK", s("VOL#u1"), "SK", s("META"), "activeClaims", n(0), "maxClaims", n(2), "orgId", s("org1")));
    lambda = new ClaimLambda(new ClaimService(db.client(), table, 60, new NoopLeaseScheduler()));
  }
  void put(Map<String,AttributeValue> item) {
    db.client().putItem(PutItemRequest.builder().tableName(table).item(new HashMap<>(item)).build());
  }
  static APIGatewayProxyRequestEvent req(Map<String,Object> claims, String body) {
    var ctx = new APIGatewayProxyRequestEvent.ProxyRequestContext();
    ctx.setAuthorizer(Map.of("claims", claims));
    return new APIGatewayProxyRequestEvent().withRequestContext(ctx).withBody(body);
  }

  @Test void volunteerClaimReturns201() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "u1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "VOLUNTEER"),
        "{\"bundleId\":\"b1\",\"needId\":\"n1\",\"qtyMin\":0}"), null);
    assertEquals(201, r.getStatusCode());
    assertTrue(r.getBody().contains("CLAIMED"));
  }

  @Test void unapprovedVolunteerIs403() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "u1", "custom:orgId", "org1", "custom:status", "PENDING", "cognito:groups", "VOLUNTEER"),
        "{\"bundleId\":\"b1\",\"needId\":\"n1\",\"qtyMin\":0}"), null);
    assertEquals(403, r.getStatusCode());
  }

  @Test void nonVolunteerIs403() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "u1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "SHELTER"),
        "{\"bundleId\":\"b1\",\"needId\":\"n1\",\"qtyMin\":0}"), null);
    assertEquals(403, r.getStatusCode());
  }

  @Test void secondClaimReturns409BundleTaken() {
    String body = "{\"bundleId\":\"b1\",\"needId\":\"n1\",\"qtyMin\":0}";
    var claims = Map.<String,Object>of("sub", "u1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "VOLUNTEER");
    assertEquals(201, lambda.handleRequest(req(claims, body), null).getStatusCode());
    var r2 = lambda.handleRequest(req(claims, body), null);
    assertEquals(409, r2.getStatusCode());
    assertTrue(r2.getBody().contains("BUNDLE_TAKEN"));
  }
}
