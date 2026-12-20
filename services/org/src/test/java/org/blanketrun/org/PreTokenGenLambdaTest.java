package org.blanketrun.org;

import com.amazonaws.services.lambda.runtime.events.CognitoUserPoolPreTokenGenerationEvent;
import com.amazonaws.services.lambda.runtime.events.CognitoUserPoolPreTokenGenerationEvent.GroupConfiguration;
import com.amazonaws.services.lambda.runtime.events.CognitoUserPoolPreTokenGenerationEvent.Request;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** ADMIN-MFA enforcement: the ADMIN group claim is withheld unless TOTP is enrolled (fail-closed). */
class PreTokenGenLambdaTest {

  private CognitoUserPoolPreTokenGenerationEvent eventWithGroups(String username, String... groups) {
    var gc = new GroupConfiguration();
    gc.setGroupsToOverride(groups);
    var req = new Request();
    req.setGroupConfiguration(gc);
    var e = new CognitoUserPoolPreTokenGenerationEvent();
    e.setRequest(req);
    e.setUserName(username);
    e.setUserPoolId("pool-1");
    return e;
  }

  /** Groups actually issued = override set if present, else the original (no override = pass through). */
  private Set<String> issuedGroups(CognitoUserPoolPreTokenGenerationEvent e) {
    String[] g = (e.getResponse() != null && e.getResponse().getClaimsOverrideDetails() != null
        && e.getResponse().getClaimsOverrideDetails().getGroupOverrideDetails() != null)
        ? e.getResponse().getClaimsOverrideDetails().getGroupOverrideDetails().getGroupsToOverride()
        : e.getRequest().getGroupConfiguration().getGroupsToOverride();
    return Set.of(g);
  }

  @Test void adminWithoutMfaLosesAdminClaim() {
    var lambda = new PreTokenGenLambda((pool, u) -> false);   // no TOTP enrolled
    var e = lambda.handleRequest(eventWithGroups("admin@example.com", "ADMIN", "LEAD"), null);
    var issued = issuedGroups(e);
    assertFalse(issued.contains("ADMIN"), "ADMIN must be stripped when MFA is not enrolled");
    assertTrue(issued.contains("LEAD"), "non-admin groups are preserved");
  }

  @Test void adminWithMfaKeepsAdminClaim() {
    var lambda = new PreTokenGenLambda((pool, u) -> true);    // TOTP enrolled
    var e = lambda.handleRequest(eventWithGroups("admin@example.com", "ADMIN"), null);
    assertTrue(issuedGroups(e).contains("ADMIN"), "ADMIN kept when MFA is enrolled");
    assertNull(e.getResponse(), "no override needed -> response left untouched (default groups apply)");
  }

  @Test void nonAdminIsUntouchedAndNeverLooksUpMfa() {
    var lambda = new PreTokenGenLambda((pool, u) -> { throw new AssertionError("MFA lookup must not run for non-admins"); });
    var e = lambda.handleRequest(eventWithGroups("vol@example.com", "VOLUNTEER"), null);
    assertTrue(issuedGroups(e).contains("VOLUNTEER"));
    assertNull(e.getResponse());
  }

  @Test void failClosedWhenUsernameMissing() {
    var lambda = new PreTokenGenLambda((pool, u) -> true);    // would say enrolled, but username is null
    var e = lambda.handleRequest(eventWithGroups(null, "ADMIN"), null);
    assertFalse(issuedGroups(e).contains("ADMIN"), "no username to verify -> strip ADMIN (fail-closed)");
  }
}
