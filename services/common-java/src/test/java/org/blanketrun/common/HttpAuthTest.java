package org.blanketrun.common;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class HttpAuthTest {
  private static APIGatewayProxyRequestEvent withClaims(Map<String, Object> claims) {
    var ctx = new APIGatewayProxyRequestEvent.ProxyRequestContext();
    ctx.setAuthorizer(Map.of("claims", claims));
    return new APIGatewayProxyRequestEvent().withRequestContext(ctx);
  }

  @Test void extractsSubAndOrg() {
    var claims = Auth.claims(withClaims(Map.of("sub", "u1", "custom:orgId", "org1", "custom:status", "APPROVED", "cognito:groups", "VOLUNTEER")));
    assertEquals("u1", Auth.sub(claims));
    assertEquals("org1", Auth.orgId(claims));
  }

  @Test void requireGroupRejectsMissing() {
    var claims = Auth.claims(withClaims(Map.of("sub", "u1", "custom:status", "APPROVED", "cognito:groups", "SHELTER")));
    var ex = assertThrows(ApiError.class, () -> Auth.requireGroup(claims, "VOLUNTEER"));
    assertEquals(403, ex.status);
  }

  @Test void missingAuthorizerIs401() {
    var ex = assertThrows(ApiError.class, () -> Auth.claims(new APIGatewayProxyRequestEvent()));
    assertEquals(401, ex.status);
  }

  @Test void requireApprovedGatesOnStatus() {
    assertEquals(403, assertThrows(ApiError.class,
        () -> Auth.requireApproved(Map.of("sub", "u1"))).status);                      // missing
    assertEquals(403, assertThrows(ApiError.class,
        () -> Auth.requireApproved(Map.of("custom:status", "PENDING"))).status);        // not approved
    Auth.requireApproved(Map.of("custom:status", "APPROVED"));                          // passes
  }

  @Test void problemJsonShape() {
    var r = Http.problem(409, "BUNDLE_TAKEN", "Just taken");
    assertEquals(409, r.getStatusCode());
    assertTrue(r.getBody().contains("\"code\":\"BUNDLE_TAKEN\""));
  }
}
