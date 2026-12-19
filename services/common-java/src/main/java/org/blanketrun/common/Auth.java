package org.blanketrun.common;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import java.util.Map;

/**
 * Reads the authenticated principal from the Cognito JWT claims that API Gateway puts on the request.
 * Tenant/identity (orgId, userId, groups) always come from the token — never the request body (arch §11).
 */
public final class Auth {
  private Auth() {}

  @SuppressWarnings("unchecked")
  public static Map<String, Object> claims(APIGatewayProxyRequestEvent req) {
    var ctx = req.getRequestContext();
    if (ctx == null || ctx.getAuthorizer() == null) throw new ApiError(401, "UNAUTHENTICATED", "No token");
    Object c = ctx.getAuthorizer().get("claims");
    if (!(c instanceof Map)) throw new ApiError(401, "UNAUTHENTICATED", "No claims");
    return (Map<String, Object>) c;
  }

  public static String sub(Map<String, Object> claims) { return str(claims, "sub"); }
  public static String orgId(Map<String, Object> claims) { return str(claims, "custom:orgId"); }

  /** City from the token (`custom:cityId`), defaulting to the pilot zone when absent. */
  public static String cityId(Map<String, Object> claims) {
    Object v = claims.get("custom:cityId");
    return v != null ? v.toString() : "del";
  }

  /**
   * Shelter the user is bound to (admin-set {@code custom:shelterId}), or null if unassigned.
   * Object-level authz for SHELTER users keys off this: a shelter user may only act on their own
   * shelter. The app client cannot write it (writeAttributes are restricted to email), so a user
   * cannot self-assign a shelter.
   */
  public static String shelterId(Map<String, Object> claims) {
    Object v = claims.get("custom:shelterId");
    return v != null ? v.toString() : null;
  }

  /** Cognito puts groups in the `cognito:groups` claim (comma- or space-separated, or a list). */
  public static boolean hasGroup(Map<String, Object> claims, String group) {
    Object g = claims.get("cognito:groups");
    return g != null && g.toString().contains(group);
  }

  public static void requireGroup(Map<String, Object> claims, String group) {
    if (!hasGroup(claims, group)) throw new ApiError(403, "FORBIDDEN", "Requires role " + group);
  }

  public static void requireAnyGroup(Map<String, Object> claims, String... groups) {
    for (String g : groups) if (hasGroup(claims, g)) return;
    throw new ApiError(403, "FORBIDDEN", "Requires one of the allowed roles");
  }

  /** Deny unless the account is APPROVED (admin approval flow sets custom:status). */
  public static void requireApproved(Map<String, Object> claims) {
    Object st = claims.get("custom:status");
    if (st == null || !"APPROVED".equals(st.toString()))
      throw new ApiError(403, "NOT_APPROVED", "Account is not approved");
  }

  private static String str(Map<String, Object> claims, String key) {
    Object v = claims.get(key);
    if (v == null) throw new ApiError(401, "UNAUTHENTICATED", "Missing claim " + key);
    return v.toString();
  }
}
