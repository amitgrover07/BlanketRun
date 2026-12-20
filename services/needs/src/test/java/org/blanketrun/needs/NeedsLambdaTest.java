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

  String table; NeedsLambda lambda; NeedsService svc;
  @BeforeEach void fresh() {
    table = "nl_" + System.nanoTime(); db.createTable(table);
    svc = new NeedsService(db.client(), table);
    svc.applyShelterRegistered("s1", "org1", "MEN", "Shelter 1");   // registry copy for org1
    lambda = new NeedsLambda(svc);
  }
  static APIGatewayProxyRequestEvent req(Map<String,Object> claims, String body) {
    var ctx = new APIGatewayProxyRequestEvent.ProxyRequestContext();
    ctx.setAuthorizer(Map.of("claims", claims));
    return new APIGatewayProxyRequestEvent().withRequestContext(ctx).withBody(body);
  }

  // Claims for a SHELTER user bound (custom:shelterId) to the given shelter.
  static Map<String,Object> shelter(String shelterId) {
    return Map.of("sub", "c1", "custom:orgId", "org1", "custom:status", "APPROVED",
        "cognito:groups", "SHELTER", "custom:shelterId", shelterId);
  }

  @Test void shelterPostsNeed201() {
    // Uses 48H (not TONIGHT) so this happy-path assertion is independent of the wall clock - TONIGHT
    // is rejected after the 4 PM IST cutoff (that rule is covered by NeedsServiceTest.tonightAllowed*).
    var r = lambda.handleRequest(req(shelter("s1"),
        "{\"shelterId\":\"s1\",\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"requested\":25,\"urgency\":\"48H\"}"), null);
    assertEquals(201, r.getStatusCode());
    assertTrue(r.getBody().contains("needIds"));
  }

  @Test void crossOrgShelterIs403() {
    svc.applyShelterRegistered("s2", "org2", "MEN", "Other org shelter");
    // Caller is bound to s2 (passes own-shelter check) but s2 is in org2 -> cross-org guard 403.
    var r = lambda.handleRequest(req(shelter("s2"),
        "{\"shelterId\":\"s2\",\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"requested\":25,\"urgency\":\"TONIGHT\"}"), null);
    assertEquals(403, r.getStatusCode());
  }

  @Test void unknownShelterIs404() {
    var r = lambda.handleRequest(req(shelter("nope"),
        "{\"shelterId\":\"nope\",\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"requested\":25,\"urgency\":\"TONIGHT\"}"), null);
    assertEquals(404, r.getStatusCode());
  }

  @Test void badInputIs400() {
    var r = lambda.handleRequest(req(shelter("s1"),
        "{\"shelterId\":\"s1\",\"itemType\":\"ROCKET\",\"size\":\"ADULT\",\"requested\":25,\"urgency\":\"TONIGHT\"}"), null);
    assertEquals(400, r.getStatusCode());
  }

  @Test void nonShelterIs403() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "c1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "VOLUNTEER"),
        "{\"shelterId\":\"s1\",\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"requested\":25,\"urgency\":\"TONIGHT\"}"), null);
    assertEquals(403, r.getStatusCode());
  }

  @Test void shelterCannotPostToAnotherShelterInSameOrg() {
    svc.applyShelterRegistered("s9", "org1", "WOMEN", "Sibling shelter (same org)");
    // Bound to s1, attempts to post for s9 (same org) -> intra-org IDOR blocked.
    var r = lambda.handleRequest(req(shelter("s1"),
        "{\"shelterId\":\"s9\",\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"requested\":25,\"urgency\":\"TONIGHT\"}"), null);
    assertEquals(403, r.getStatusCode());
  }

  @Test void shelterWithoutBindingIs403() {
    var r = lambda.handleRequest(req(
        Map.of("sub", "c1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "SHELTER"),
        "{\"shelterId\":\"s1\",\"itemType\":\"BLANKET\",\"size\":\"ADULT\",\"requested\":25,\"urgency\":\"TONIGHT\"}"), null);
    assertEquals(403, r.getStatusCode());
  }
}
