package org.blanketrun.org;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.CognitoUserPoolPreTokenGenerationEvent;
import com.amazonaws.services.lambda.runtime.events.CognitoUserPoolPreTokenGenerationEvent.ClaimsOverrideDetails;
import com.amazonaws.services.lambda.runtime.events.CognitoUserPoolPreTokenGenerationEvent.GroupConfiguration;
import com.amazonaws.services.lambda.runtime.events.CognitoUserPoolPreTokenGenerationEvent.Response;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.cognitoidentityprovider.CognitoIdentityProviderClient;

import java.util.Arrays;

/**
 * ADMIN-MFA enforcement (the control deferred in amplify/auth/resource.ts). Cognito pre-token
 * generation trigger: it withholds the ADMIN group claim from the issued tokens unless the user has
 * a TOTP (software-token) MFA factor enrolled. Because every /admin route is gated on the ADMIN group
 * claim, an admin who has not enrolled MFA simply cannot exercise admin privileges - their tokens
 * carry no ADMIN group.
 *
 * FAIL-CLOSED: if the enrollment lookup errors for any reason, ADMIN is stripped (deny the elevated
 * claim) rather than passed through. Non-admin sign-ins are untouched and never trigger a lookup.
 *
 * The trigger is attached to the user pool and granted cognito-idp:AdminGetUser in amplify/backend.ts.
 *
 * RESIDUAL RISK (known limitation, not fully closable in a single OPTIONAL-MFA pool):
 * This proves the user HAS TOTP enrolled, not that the CURRENT session was MFA-authenticated. Because
 * the pool's MFA mode is OPTIONAL (so volunteers are not forced into MFA), an admin's very first
 * sign-in is password-only; they can self-enroll TOTP in that single-factor session and this trigger
 * will then grant ADMIN on the next token. So MFA does NOT defend against a compromised password
 * during the pre-enrollment window - an attacker who knows an admin's password could enroll their own
 * authenticator and gain ADMIN. Steady state IS protected: once TOTP is PREFERRED, Cognito challenges
 * for the second factor on every subsequent sign-in. Exposure is further bounded because the ADMIN
 * group is only assignable by an existing MFA-admin (AdminAddUserToGroup is ADMIN-gated), and the web
 * client forces a global sign-out immediately after enrollment so the honest flow re-auths with MFA.
 * FULL enforcement (gating ADMIN on an MFA-authenticated session) requires either a SEPARATE admin
 * user pool with MFA mode REQUIRED, or an out-of-band admin approval of each enrollment. Do that
 * before production if admins handle sensitive data.
 */
public class PreTokenGenLambda
    implements RequestHandler<CognitoUserPoolPreTokenGenerationEvent, CognitoUserPoolPreTokenGenerationEvent> {

  static final String ADMIN = "ADMIN";
  static final String TOTP = "SOFTWARE_TOKEN_MFA";

  /**
   * Seam: resolves whether a username has the TOTP factor enrolled. Injectable for tests. The pool id
   * comes from the trigger event (not an env var) so the CDK trigger wiring has no function->pool
   * dependency to pair with the pool->function trigger - that pairing would be a deploy cycle.
   */
  interface MfaCheck { boolean enrolled(String poolId, String username); }

  private final MfaCheck mfa;

  PreTokenGenLambda(MfaCheck mfa) { this.mfa = mfa; }

  public PreTokenGenLambda() {
    CognitoIdentityProviderClient cog =
        CognitoIdentityProviderClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    // Real check: AdminGetUser, TOTP enrolled. Any error -> false (fail-closed).
    this.mfa = (poolId, username) -> {
      try {
        var res = cog.adminGetUser(r -> r.userPoolId(poolId).username(username));
        return res.userMFASettingList() != null && res.userMFASettingList().contains(TOTP);
      } catch (Exception e) {
        return false;
      }
    };
  }

  @Override
  public CognitoUserPoolPreTokenGenerationEvent handleRequest(
      CognitoUserPoolPreTokenGenerationEvent event, Context ctx) {
    var gc = event.getRequest() == null ? null : event.getRequest().getGroupConfiguration();
    String[] groups = gc == null ? null : gc.getGroupsToOverride();

    // Not an admin sign-in -> leave the token exactly as-is (default groups apply). No lookup.
    if (groups == null || Arrays.stream(groups).noneMatch(ADMIN::equals)) return event;

    // Admin sign-in: keep ADMIN only if TOTP is enrolled; otherwise strip it (fail-closed).
    String username = resolveUsername(event);
    String poolId = resolvePoolId(event);
    if (username != null && poolId != null && mfa.enrolled(poolId, username))
      return event;   // enrolled -> pass through, keep ADMIN

    String[] kept = Arrays.stream(groups).filter(g -> !ADMIN.equals(g)).toArray(String[]::new);
    var override = new GroupConfiguration();
    override.setGroupsToOverride(kept);
    override.setIamRolesToOverride(gc.getIamRolesToOverride());
    override.setPreferredRole(gc.getPreferredRole());
    var claims = new ClaimsOverrideDetails();
    claims.setGroupOverrideDetails(override);
    var resp = new Response();
    resp.setClaimsOverrideDetails(claims);
    event.setResponse(resp);
    return event;
  }

  private static String resolveUsername(CognitoUserPoolPreTokenGenerationEvent event) {
    try { return event.getUserName(); } catch (Exception e) { return null; }
  }

  private static String resolvePoolId(CognitoUserPoolPreTokenGenerationEvent event) {
    try { return event.getUserPoolId(); } catch (Exception e) { return null; }
  }
}
