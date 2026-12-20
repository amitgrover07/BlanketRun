package org.blanketrun.inventory;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class InventoryLambdaTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table; InventoryLambda lambda; InventoryService svc;
  @BeforeEach void fresh() {
    table = "il_" + System.nanoTime(); db.createTable(table);
    svc = new InventoryService(db.client(), table);
    svc.applyPointRegistered("p1", "org1", "Point 1", "LN");   // registry copy for org1
    lambda = new InventoryLambda(svc);
  }
  static APIGatewayProxyRequestEvent req(Map<String,Object> claims, String body) {
    var ctx = new APIGatewayProxyRequestEvent.ProxyRequestContext();
    ctx.setAuthorizer(Map.of("claims", claims));
    return new APIGatewayProxyRequestEvent().withRequestContext(ctx).withBody(body);
  }

  @Test void leadCreatesBundle201() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "l1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "LEAD"),
        "{\"pointId\":\"p1\",\"pointCode\":\"LN\",\"lines\":[{\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"qty\":10}]}"), null);
    assertEquals(201, r.getStatusCode());
    assertTrue(r.getBody().contains("bundleId"));
  }

  @Test void crossOrgPointIs403() {
    svc.applyPointRegistered("p2", "org2", "Other org point", "XX");
    var r = lambda.handleRequest(req(
        Map.of("sub", "l1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "LEAD"),
        "{\"pointId\":\"p2\",\"pointCode\":\"LN\",\"lines\":[{\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"qty\":10}]}"), null);
    assertEquals(403, r.getStatusCode());
  }

  @Test void unknownPointIs404() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "l1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "LEAD"),
        "{\"pointId\":\"nope\",\"pointCode\":\"LN\",\"lines\":[{\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"qty\":10}]}"), null);
    assertEquals(404, r.getStatusCode());
  }

  @Test void nonLeadIs403() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "l1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "VOLUNTEER"),
        "{\"pointId\":\"p1\",\"pointCode\":\"LN\",\"lines\":[{\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"qty\":10}]}"), null);
    assertEquals(403, r.getStatusCode());
  }

  @Test void leadListsOnlyOwnOrgPoints() {
    svc.applyPointRegistered("p2", "org2", "Other point", "XX");
    var r = req(Map.of("sub", "l1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "LEAD"), null)
        .withHttpMethod("GET").withResource("/points");
    var res = lambda.handleRequest(r, null);
    assertEquals(200, res.getStatusCode());
    assertTrue(res.getBody().contains("\"p1\""));
    assertFalse(res.getBody().contains("\"p2\""));
  }

  @Test void leadVoidsAtPointBundle() {
    var created = svc.createBundle(new CreateBundleCommand("p1", "LN", "org1",
        java.util.List.of(new BundleLine("JACKET", "ADULT", 10)))).get(0);
    var r = req(Map.of("sub", "l1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "LEAD"),
        "{\"pointId\":\"p1\",\"reason\":\"DUPLICATE\"}")
        .withHttpMethod("POST").withResource("/bundles/{bundleId}/void")
        .withPathParameters(Map.of("bundleId", created.bundleId()));
    var res = lambda.handleRequest(r, null);
    assertEquals(200, res.getStatusCode());
    assertTrue(res.getBody().contains("VOID"));
  }
}
