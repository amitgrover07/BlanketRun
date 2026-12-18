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

  String table; InventoryLambda lambda;
  @BeforeEach void fresh() {
    table = "il_" + System.nanoTime(); db.createTable(table);
    lambda = new InventoryLambda(new InventoryService(db.client(), table));
  }
  static APIGatewayProxyRequestEvent req(Map<String,Object> claims, String body) {
    var ctx = new APIGatewayProxyRequestEvent.ProxyRequestContext();
    ctx.setAuthorizer(Map.of("claims", claims));
    return new APIGatewayProxyRequestEvent().withRequestContext(ctx).withBody(body);
  }

  @Test void leadCreatesBundle201() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "l1", "custom:orgId", "org1", "cognito:groups", "LEAD"),
        "{\"pointId\":\"p1\",\"pointCode\":\"LN\",\"lines\":[{\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"qty\":10}]}"), null);
    assertEquals(201, r.getStatusCode());
    assertTrue(r.getBody().contains("bundleId"));
  }

  @Test void nonLeadIs403() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "l1", "custom:orgId", "org1", "cognito:groups", "VOLUNTEER"),
        "{\"pointId\":\"p1\",\"pointCode\":\"LN\",\"lines\":[{\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"qty\":10}]}"), null);
    assertEquals(403, r.getStatusCode());
  }
}
