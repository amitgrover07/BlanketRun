package org.blanketrun.needs;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class NeedsLambdaTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table; NeedsLambda lambda;
  @BeforeEach void fresh() {
    table = "nl_" + System.nanoTime(); db.createTable(table);
    lambda = new NeedsLambda(new NeedsService(db.client(), table));
  }
  static APIGatewayProxyRequestEvent req(Map<String,Object> claims, String body) {
    var ctx = new APIGatewayProxyRequestEvent.ProxyRequestContext();
    ctx.setAuthorizer(Map.of("claims", claims));
    return new APIGatewayProxyRequestEvent().withRequestContext(ctx).withBody(body);
  }

  @Test void shelterPostsNeed201() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "c1", "custom:orgId", "org1", "cognito:groups", "SHELTER"),
        "{\"shelterId\":\"s1\",\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"requested\":25,\"urgency\":\"TONIGHT\"}"), null);
    assertEquals(201, r.getStatusCode());
    assertTrue(r.getBody().contains("needIds"));
  }

  @Test void nonShelterIs403() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "c1", "custom:orgId", "org1", "cognito:groups", "VOLUNTEER"),
        "{\"shelterId\":\"s1\",\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"requested\":25,\"urgency\":\"TONIGHT\"}"), null);
    assertEquals(403, r.getStatusCode());
  }
}
