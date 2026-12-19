package org.blanketrun.needs;

import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NeedsGetLambdaTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  NeedsGetLambda lambda;

  @BeforeEach void fresh() {
    table = "ng_" + System.nanoTime();
    db.createTable(table);
    var svc = new NeedsService(db.client(), table);
    svc.applyShelterRegistered("s1", "org1", "MEN", "Shelter 1");
    svc.applyShelterRegistered("s9", "org1", "WOMEN", "Sibling shelter");
    svc.postNeeds(new PostNeedsCommand("s1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 20, "HIGH"))));
    lambda = new NeedsGetLambda(new NeedsQueryService(db.client(), table));
  }

  static APIGatewayProxyRequestEvent req(Map<String, Object> claims, String shelterId) {
    var ctx = new APIGatewayProxyRequestEvent.ProxyRequestContext();
    ctx.setAuthorizer(Map.of("claims", claims));
    var e = new APIGatewayProxyRequestEvent().withRequestContext(ctx);
    if (shelterId != null) e.withQueryStringParameters(Map.of("shelterId", shelterId));
    return e;
  }
  static Map<String, Object> shelter(String shelterId) {
    return Map.of("sub", "c1", "custom:orgId", "org1", "custom:status", "APPROVED",
        "cognito:groups", "SHELTER", "custom:shelterId", shelterId);
  }
  static Map<String, Object> lead() {
    return Map.of("sub", "L1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "LEAD");
  }

  @Test void boundShelterReadsOwnNeeds() {
    var r = lambda.handleRequest(req(shelter("s1"), "s1"), null);
    assertEquals(200, r.getStatusCode());
    assertTrue(r.getBody().contains("needs"));
  }

  @Test void shelterQueryParamDefaultsToOwnWhenOmitted() {
    var r = lambda.handleRequest(req(shelter("s1"), null), null);
    assertEquals(200, r.getStatusCode(), "no shelterId param -> pinned to own shelter");
  }

  @Test void shelterCannotReadAnotherShelterSameOrg() {
    var r = lambda.handleRequest(req(shelter("s1"), "s9"), null);   // intra-org IDOR attempt
    assertEquals(403, r.getStatusCode());
  }

  @Test void unboundShelterIs403() {
    var claims = Map.<String, Object>of("sub", "c1", "custom:orgId", "org1",
        "custom:status", "APPROVED", "cognito:groups", "SHELTER");
    assertEquals(403, lambda.handleRequest(req(claims, "s1"), null).getStatusCode());
  }

  @Test void leadMayReadAnyShelterInOrg() {
    assertEquals(200, lambda.handleRequest(req(lead(), "s9"), null).getStatusCode());
  }

  @Test void leadMissingShelterIdIs400() {
    assertEquals(400, lambda.handleRequest(req(lead(), null), null).getStatusCode());
  }
}
