package org.blanketrun.org;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.Auth;
import org.blanketrun.common.Http;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.cognitoidentityprovider.CognitoIdentityProviderClient;
import software.amazon.awssdk.services.cognitoidentityprovider.model.*;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.security.SecureRandom;
import java.util.*;

/**
 * Admin console backend: provision the whole tenant from the UI - shelters, collection points, and
 * users (named people with a role + tenant claims + approval). ADMIN group only, and everything is
 * pinned to the calling admin's OWN orgId from the JWT, so one org's admin can never touch another
 * org's registry or create users in another tenant.
 *
 * ADMIN-MFA: admins live in a SEPARATE Cognito user pool with MFA REQUIRED (amplify/stacks/admin-auth.ts).
 * The API Gateway admin authorizer accepts ONLY admin-pool tokens for /admin, and that pool forces a
 * second factor at every sign-in, so every request here comes from a provably MFA-authenticated admin
 * session. This handler still re-checks the ADMIN group and pins orgId/cityId from the token.
 * Provisioning writes ADMIN users to the admin pool and all other roles to the main pool; new users get
 * a server-generated TEMPORARY password (force-change at first sign-in), never a caller-supplied one.
 * A new ADMIN's temp password is NEVER emailed (emailing it would let whoever reads the inbox complete
 * the first sign-in and enroll their own TOTP, bypassing MFA); it is returned once to the creating admin
 * to hand over out of band. Non-admin invites are emailed by Cognito.
 */
public class AdminLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Set<String> ROLES = Set.of("ADMIN", "LEAD", "SHELTER", "VOLUNTEER");
  private static final SecureRandom RNG = new SecureRandom();

  private final AdminService admin;
  private final CognitoIdentityProviderClient cog;
  private final String poolId;        // main pool: SHELTER / LEAD / VOLUNTEER
  private final String adminPoolId;   // separate MFA-REQUIRED pool: ADMIN users

  record ShelterBody(String shelterId, String name, String type, String cityId) {}
  record PointBody(String pointId, String name, String pointCode, String cityId) {}
  record UserBody(String email, String role, String shelterId, Integer maxClaims, String cityId) {}
  record UpdateUserBody(String email, String role, String shelterId, Integer maxClaims, Boolean syncActiveClaims) {}

  public AdminLambda(AdminService admin, CognitoIdentityProviderClient cog, String poolId, String adminPoolId) {
    this.admin = admin; this.cog = cog; this.poolId = poolId; this.adminPoolId = adminPoolId;
  }

  public AdminLambda() {
    DynamoDbClient ddb = DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    this.admin = new AdminService(ddb, System.getenv("NEEDS_TABLE"),
        System.getenv("INVENTORY_TABLE"), System.getenv("RUNS_TABLE"));
    this.cog = CognitoIdentityProviderClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    this.poolId = System.getenv("USER_POOL_ID");
    this.adminPoolId = System.getenv("ADMIN_USER_POOL_ID");
  }

  /** The pool a user of the given role is provisioned in: ADMINs live in the MFA-required admin pool. */
  private String poolForRole(String role) { return "ADMIN".equals(role) ? adminPoolId : poolId; }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireGroup(claims, "ADMIN");
      Auth.requireApproved(claims);
      String orgId = Auth.orgId(claims);
      if (orgId == null) throw new ApiError(403, "NO_TENANT", "Admin has no org claim");
      String adminCity = Auth.cityId(claims);
      String callerSub = Auth.sub(claims);

      String resource = req.getResource() == null ? "" : req.getResource();
      String method = req.getHttpMethod() == null ? "" : req.getHttpMethod();

      if (resource.endsWith("/admin/shelters")) {
        if (method.equals("GET")) return Http.json(200, Map.of("shelters", admin.listShelters(orgId)));
        if (method.equals("POST")) return createShelter(orgId, adminCity, req.getBody());
      } else if (resource.endsWith("/admin/points")) {
        if (method.equals("GET")) return Http.json(200, Map.of("points", admin.listPoints(orgId)));
        if (method.equals("POST")) return createPoint(orgId, adminCity, req.getBody());
      } else if (resource.endsWith("/admin/users")) {
        if (method.equals("GET")) return Http.json(200, Map.of("users", listUsers(orgId)));
        if (method.equals("POST")) return createUser(orgId, adminCity, req.getBody());
        if (method.equals("PATCH")) return updateUser(orgId, req.getBody());
        if (method.equals("DELETE")) return deleteUser(orgId, callerSub, queryParam(req, "email"));
      }
      return Http.fromError(new ApiError(404, "NOT_FOUND", "Unknown admin route"));
    } catch (ApiError e) {
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }

  private APIGatewayProxyResponseEvent createShelter(String orgId, String adminCity, String body) throws Exception {
    var b = JSON.readValue(body, ShelterBody.class);
    if (b == null || blank(b.shelterId()) || blank(b.name()))
      throw new ApiError(400, "BAD_REQUEST", "shelterId and name required");
    String type = blank(b.type()) ? "GENERAL" : b.type();
    admin.createShelter(orgId, city(adminCity, b.cityId()), b.shelterId().trim(), b.name().trim(), type);
    return Http.json(201, Map.of("shelterId", b.shelterId().trim()));
  }

  private APIGatewayProxyResponseEvent createPoint(String orgId, String adminCity, String body) throws Exception {
    var b = JSON.readValue(body, PointBody.class);
    if (b == null || blank(b.pointId()) || blank(b.name()))
      throw new ApiError(400, "BAD_REQUEST", "pointId and name required");
    String code = blank(b.pointCode()) ? b.pointId().trim() : b.pointCode().trim();
    admin.createPoint(orgId, city(adminCity, b.cityId()), b.pointId().trim(), b.name().trim(), code);
    return Http.json(201, Map.of("pointId", b.pointId().trim()));
  }

  private APIGatewayProxyResponseEvent createUser(String orgId, String adminCity, String body) throws Exception {
    var b = JSON.readValue(body, UserBody.class);
    if (b == null || blank(b.email()) || b.role() == null || !ROLES.contains(b.role()))
      throw new ApiError(400, "BAD_REQUEST", "email and a valid role are required");
    String shelterId = null;
    if ("SHELTER".equals(b.role())) {
      if (blank(b.shelterId()))
        throw new ApiError(400, "BAD_REQUEST", "a SHELTER user needs a shelterId binding");
      shelterId = b.shelterId().trim();
      // Cross-tenant IDOR guard: the shelter must exist AND belong to this admin's org. Otherwise an
      // admin could bind a user to another tenant's shelter. Checked before any Cognito write.
      if (!orgId.equals(admin.shelterOrg(shelterId)))
        throw new ApiError(404, "SHELTER_NOT_FOUND", "No such shelter in your org");
    }
    String email = b.email().trim();
    String cityId = city(adminCity, b.cityId());
    // ADMINs are provisioned in the separate MFA-REQUIRED admin pool; everyone else in the main pool.
    final String targetPool = poolForRole(b.role());
    // Server-generated temporary password only - never caller-supplied. Set non-permanent so Cognito
    // forces a new password at first sign-in (Login.tsx); the admin pool additionally forces TOTP setup.
    String password = generatePassword();
    int maxClaims = b.maxClaims() == null ? 3 : Math.max(1, Math.min(20, b.maxClaims()));

    // 1) create the user with the temporary password.
    //    NON-ADMIN roles (main pool): Cognito emails the standard invitation (username + temp password)
    //    to the user; convenient, and these are lower-privilege accounts.
    //    ADMIN role: the invitation email is SUPPRESSED on purpose. Admin MFA (TOTP) is enrolled by
    //    whoever completes the FIRST sign-in, so anyone who could read an emailed admin credential could
    //    enroll their own authenticator and bypass MFA entirely. The admin temp password is therefore
    //    NEVER emailed - it is returned once to the creating (already-MFA'd) admin over HTTPS and handed
    //    to the new admin out of band. The temp password is non-permanent (force-change at first
    //    sign-in). (NOTE: non-admin invites use Cognito's default email - low volume/deliverability;
    //    configure SES on the main pool for production.)
    final boolean emailInvite = !"ADMIN".equals(b.role());
    try {
      cog.adminCreateUser(r -> {
        r.userPoolId(targetPool).username(email)
            .temporaryPassword(password)
            .userAttributes(
                AttributeType.builder().name("email").value(email).build(),
                AttributeType.builder().name("email_verified").value("true").build());
        if (emailInvite) r.desiredDeliveryMediums(DeliveryMediumType.EMAIL);
        else r.messageAction(MessageActionType.SUPPRESS);   // ADMIN: no emailed credential
      });
    } catch (UsernameExistsException e) {
      throw new ApiError(409, "USER_EXISTS", "A user with that email already exists");
    }
    // 2) group, 3) tenant + approval attrs
    cog.adminAddUserToGroup(r -> r.userPoolId(targetPool).username(email).groupName(b.role()));
    var attrs = new ArrayList<AttributeType>(List.of(
        AttributeType.builder().name("custom:orgId").value(orgId).build(),
        AttributeType.builder().name("custom:cityId").value(cityId).build(),
        AttributeType.builder().name("custom:status").value("APPROVED").build()));
    if (shelterId != null)
      attrs.add(AttributeType.builder().name("custom:shelterId").value(shelterId).build());
    cog.adminUpdateUserAttributes(r -> r.userPoolId(targetPool).username(email).userAttributes(attrs));

    // 5) volunteer bookkeeping record (keyed by Cognito sub) so claims can check the claim limit
    String sub = subOf(targetPool, email);
    if ("VOLUNTEER".equals(b.role()) && sub != null) admin.createVolunteerRecord(orgId, sub, maxClaims, email);

    var out = new LinkedHashMap<String, Object>();
    out.put("email", email); out.put("role", b.role()); out.put("sub", sub);
    out.put("emailed", emailInvite);     // true for non-admins (Cognito emailed the invite); false for ADMIN
    out.put("tempPassword", password);   // returned once to the admin; for ADMIN this is the ONLY delivery (hand over out of band); never logged
    return Http.json(201, out);
  }

  /**
   * Update an operational user's role (LEAD / SHELTER / VOLUNTEER) and/or shelter binding.
   * ADMIN accounts in the separate MFA pool cannot be demoted here, and main-pool accounts cannot be
   * promoted to ADMIN (create a dedicated ADMIN account instead so TOTP MFA is enrolled).
   */
  private APIGatewayProxyResponseEvent updateUser(String orgId, String body) throws Exception {
    var b = JSON.readValue(body, UpdateUserBody.class);
    if (b == null || blank(b.email()) || blank(b.role()) || !ROLES.contains(b.role()))
      throw new ApiError(400, "BAD_REQUEST", "email and a valid role are required");
    String email = b.email().trim();
    String targetRole = b.role().trim();
    if ("ADMIN".equals(targetRole))
      throw new ApiError(400, "CANNOT_PROMOTE_TO_ADMIN", "Create a new ADMIN user instead so MFA is enrolled");

    FoundUser found = findOrgUser(orgId, email);
    List<String> existingGroups = groupsOf(found.poolId(), found.username());
    if (adminPoolId.equals(found.poolId()) || existingGroups.contains("ADMIN"))
      throw new ApiError(400, "CANNOT_CHANGE_ADMIN_ROLE", "ADMIN pool accounts cannot change roles here");

    String shelterId = null;
    if ("SHELTER".equals(targetRole)) {
      if (blank(b.shelterId()))
        throw new ApiError(400, "BAD_REQUEST", "a SHELTER user needs a shelterId binding");
      shelterId = b.shelterId().trim();
      if (!orgId.equals(admin.shelterOrg(shelterId)))
        throw new ApiError(404, "SHELTER_NOT_FOUND", "No such shelter in your org");
    }

    for (String g : existingGroups) {
      if (!g.equals(targetRole)) {
        cog.adminRemoveUserFromGroup(r -> r.userPoolId(found.poolId()).username(found.username()).groupName(g));
      }
    }
    if (!existingGroups.contains(targetRole)) {
      cog.adminAddUserToGroup(r -> r.userPoolId(found.poolId()).username(found.username()).groupName(targetRole));
    }

    if (shelterId != null) {
      final String boundShelter = shelterId;
      cog.adminUpdateUserAttributes(r -> r.userPoolId(found.poolId()).username(found.username())
          .userAttributes(AttributeType.builder().name("custom:shelterId").value(boundShelter).build()));
    } else if (!blank(found.attrs().get("custom:shelterId"))) {
      cog.adminDeleteUserAttributes(r -> r.userPoolId(found.poolId()).username(found.username())
          .userAttributeNames("custom:shelterId"));
    }

    Integer activeClaims = null;
    Integer maxClaimsOut = null;
    if ("VOLUNTEER".equals(targetRole)) {
      int maxClaims = b.maxClaims() == null ? 3 : Math.max(1, Math.min(20, b.maxClaims()));
      String sub = found.attrs().get("sub");
      if (!blank(sub)) {
        var st = admin.upsertVolunteerRecord(orgId, sub, maxClaims, email, Boolean.TRUE.equals(b.syncActiveClaims()));
        activeClaims = st.activeClaims();
        maxClaimsOut = st.maxClaims();
      }
    }

    var out = new LinkedHashMap<String, Object>();
    out.put("email", email);
    out.put("role", targetRole);
    out.put("shelterId", shelterId == null ? "" : shelterId);
    if (activeClaims != null) {
      out.put("activeClaims", activeClaims);
      out.put("maxClaims", maxClaimsOut);
    }
    out.put("reauthRequired", true);
    return Http.json(200, out);
  }

  private APIGatewayProxyResponseEvent deleteUser(String orgId, String callerSub, String rawEmail) {
    if (blank(rawEmail)) throw new ApiError(400, "BAD_REQUEST", "email query parameter required");
    String email = rawEmail.trim();
    FoundUser found = findOrgUser(orgId, email);
    String targetSub = found.attrs().get("sub");
    if (!blank(callerSub) && callerSub.equals(targetSub))
      throw new ApiError(400, "CANNOT_DELETE_SELF", "You cannot delete your own active admin account");

    cog.adminDeleteUser(r -> r.userPoolId(found.poolId()).username(found.username()));
    if (!blank(targetSub)) admin.deleteVolunteerIfIdle(targetSub, orgId);
    return Http.json(200, Map.of("deleted", email));
  }

  private record FoundUser(String poolId, String username, Map<String, String> attrs) {}

  private FoundUser findOrgUser(String orgId, String email) {
    for (String pool : List.of(poolId, adminPoolId)) {
      if (blank(pool)) continue;
      try {
        var res = cog.adminGetUser(r -> r.userPoolId(pool).username(email));
        Map<String, String> a = new HashMap<>();
        for (var at : res.userAttributes()) a.put(at.name(), at.value());
        if (!orgId.equals(a.get("custom:orgId"))) continue;
        return new FoundUser(pool, res.username() == null ? email : res.username(), a);
      } catch (UserNotFoundException ignored) {
        // check the next pool
      }
    }
    throw new ApiError(404, "USER_NOT_FOUND", "No such user in your org");
  }

  private static String queryParam(APIGatewayProxyRequestEvent req, String name) {
    var q = req.getQueryStringParameters();
    return q == null ? null : q.get(name);
  }

  /** People in the org across BOTH pools: operational roles (main) and admins (admin pool). */
  private List<Map<String, Object>> listUsers(String orgId) {
    var volStats = admin.listVolunteerStats(orgId);
    var out = new ArrayList<Map<String, Object>>();
    listUsersInPool(poolId, orgId, volStats, out);
    listUsersInPool(adminPoolId, orgId, volStats, out);
    return out;
  }

  private void listUsersInPool(String pool, String orgId, Map<String, AdminService.VolStats> volStats,
      List<Map<String, Object>> out) {
    String token = null;
    do {
      final String t = token;
      var res = cog.listUsers(r -> { r.userPoolId(pool).limit(60); if (t != null) r.paginationToken(t); });
      for (var u : res.users()) {
        Map<String, String> a = new HashMap<>();
        for (var at : u.attributes()) a.put(at.name(), at.value());
        if (!orgId.equals(a.get("custom:orgId"))) continue;   // other-tenant users hidden
        var groups = groupsOf(pool, u.username());
        String sub = a.getOrDefault("sub", u.username());
        var o = new LinkedHashMap<String, Object>();
        o.put("email", a.getOrDefault("email", u.username()));
        o.put("sub", sub);
        o.put("status", a.getOrDefault("custom:status", "-"));
        o.put("shelterId", a.getOrDefault("custom:shelterId", ""));
        o.put("enabled", u.enabled());
        o.put("groups", groups);
        var vs = volStats.get(sub);
        if (vs != null) {
          o.put("activeClaims", vs.activeClaims());
          o.put("maxClaims", vs.maxClaims());
        } else if (groups.contains("VOLUNTEER")) {
          o.put("volRecordMissing", true);
        }
        out.add(o);
      }
      token = res.paginationToken();
    } while (token != null);
  }

  private List<String> groupsOf(String pool, String username) {
    try {
      return cog.adminListGroupsForUser(r -> r.userPoolId(pool).username(username))
          .groups().stream().map(GroupType::groupName).toList();
    } catch (Exception e) { return List.of(); }
  }

  private String subOf(String pool, String email) {
    try {
      return cog.adminGetUser(r -> r.userPoolId(pool).username(email)).userAttributes().stream()
          .filter(a -> a.name().equals("sub")).map(AttributeType::value).findFirst().orElse(null);
    } catch (Exception e) { return null; }
  }

  private static String city(String adminCity, String bodyCity) {
    String c = blank(bodyCity) ? adminCity : bodyCity.trim();
    if (blank(c)) throw new ApiError(400, "BAD_REQUEST", "cityId required (admin has none; pass one)");
    return c;
  }

  /** Pool-policy-satisfying random password (upper/lower/digit/symbol), returned to the admin once. */
  static String generatePassword() {
    String U = "ABCDEFGHJKLMNPQRSTUVWXYZ", L = "abcdefghijkmnpqrstuvwxyz", D = "23456789", S = "!#$%*?";
    String all = U + L + D + S;
    var sb = new StringBuilder();
    sb.append(U.charAt(RNG.nextInt(U.length()))).append(L.charAt(RNG.nextInt(L.length())))
      .append(D.charAt(RNG.nextInt(D.length()))).append(S.charAt(RNG.nextInt(S.length())));
    for (int i = 0; i < 10; i++) sb.append(all.charAt(RNG.nextInt(all.length())));
    return sb.toString();
  }

  private static boolean blank(String s) { return s == null || s.isBlank(); }
}
