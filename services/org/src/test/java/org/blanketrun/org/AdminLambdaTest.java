package org.blanketrun.org;

import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.cognitoidentityprovider.CognitoIdentityProviderClient;
import software.amazon.awssdk.services.cognitoidentityprovider.model.*;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests AdminLambda role/shelter reassignment (PATCH /admin/users) and user deletion
 * (DELETE /admin/users), including tenant isolation, admin-pool boundary, and self-delete guard.
 */
class AdminLambdaTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  static final String MAIN_POOL = "pool-main";
  static final String ADMIN_POOL = "pool-admin";

  AdminService adminSvc;
  FakeCognito cogState;
  AdminLambda lambda;

  static class PoolUser {
    final String poolId;
    final String username;
    final Map<String, String> attrs = new LinkedHashMap<>();
    final Set<String> groups = new LinkedHashSet<>();

    PoolUser(String poolId, String username, String sub, String orgId, String role) {
      this.poolId = poolId;
      this.username = username;
      this.attrs.put("sub", sub);
      this.attrs.put("email", username);
      this.attrs.put("custom:orgId", orgId);
      this.attrs.put("custom:status", "APPROVED");
      this.groups.add(role);
    }
  }

  static class FakeCognito {
    final Map<String, Map<String, PoolUser>> pools = new HashMap<>(Map.of(
        MAIN_POOL, new LinkedHashMap<>(),
        ADMIN_POOL, new LinkedHashMap<>()));

    void seed(PoolUser u) { pools.get(u.poolId).put(u.username, u); }

    PoolUser get(String poolId, String username) {
      var u = pools.getOrDefault(poolId, Map.of()).get(username);
      if (u == null) throw UserNotFoundException.builder().message("not found").build();
      return u;
    }

    @SuppressWarnings("unchecked")
    CognitoIdentityProviderClient client() {
      return (CognitoIdentityProviderClient) Proxy.newProxyInstance(
          CognitoIdentityProviderClient.class.getClassLoader(),
          new Class<?>[] { CognitoIdentityProviderClient.class },
          (proxy, method, args) -> {
            String name = method.getName();
            if ("serviceName".equals(name)) return "cognito-idp";
            if ("close".equals(name)) return null;
            if (args != null && args.length == 1 && args[0] instanceof Consumer<?> fn) {
              return switch (name) {
                case "adminGetUser" -> {
                  var b = AdminGetUserRequest.builder();
                  ((Consumer<AdminGetUserRequest.Builder>) fn).accept(b);
                  var r = b.build();
                  var u = get(r.userPoolId(), r.username());
                  yield AdminGetUserResponse.builder()
                      .username(u.username)
                      .userAttributes(u.attrs.entrySet().stream()
                          .map(e -> AttributeType.builder().name(e.getKey()).value(e.getValue()).build())
                          .toList())
                      .build();
                }
                case "adminListGroupsForUser" -> {
                  var b = AdminListGroupsForUserRequest.builder();
                  ((Consumer<AdminListGroupsForUserRequest.Builder>) fn).accept(b);
                  var r = b.build();
                  var u = get(r.userPoolId(), r.username());
                  yield AdminListGroupsForUserResponse.builder()
                      .groups(u.groups.stream().map(g -> GroupType.builder().groupName(g).build()).toList())
                      .build();
                }
                case "adminAddUserToGroup" -> {
                  var b = AdminAddUserToGroupRequest.builder();
                  ((Consumer<AdminAddUserToGroupRequest.Builder>) fn).accept(b);
                  var r = b.build();
                  get(r.userPoolId(), r.username()).groups.add(r.groupName());
                  yield AdminAddUserToGroupResponse.builder().build();
                }
                case "adminRemoveUserFromGroup" -> {
                  var b = AdminRemoveUserFromGroupRequest.builder();
                  ((Consumer<AdminRemoveUserFromGroupRequest.Builder>) fn).accept(b);
                  var r = b.build();
                  get(r.userPoolId(), r.username()).groups.remove(r.groupName());
                  yield AdminRemoveUserFromGroupResponse.builder().build();
                }
                case "adminUpdateUserAttributes" -> {
                  var b = AdminUpdateUserAttributesRequest.builder();
                  ((Consumer<AdminUpdateUserAttributesRequest.Builder>) fn).accept(b);
                  var r = b.build();
                  var u = get(r.userPoolId(), r.username());
                  for (var at : r.userAttributes()) u.attrs.put(at.name(), at.value());
                  yield AdminUpdateUserAttributesResponse.builder().build();
                }
                case "adminDeleteUserAttributes" -> {
                  var b = AdminDeleteUserAttributesRequest.builder();
                  ((Consumer<AdminDeleteUserAttributesRequest.Builder>) fn).accept(b);
                  var r = b.build();
                  var u = get(r.userPoolId(), r.username());
                  for (var k : r.userAttributeNames()) u.attrs.remove(k);
                  yield AdminDeleteUserAttributesResponse.builder().build();
                }
                case "adminDeleteUser" -> {
                  var b = AdminDeleteUserRequest.builder();
                  ((Consumer<AdminDeleteUserRequest.Builder>) fn).accept(b);
                  var r = b.build();
                  get(r.userPoolId(), r.username()); // assert exists
                  pools.get(r.userPoolId()).remove(r.username());
                  yield AdminDeleteUserResponse.builder().build();
                }
                case "listUsers" -> {
                  var b = ListUsersRequest.builder();
                  ((Consumer<ListUsersRequest.Builder>) fn).accept(b);
                  var r = b.build();
                  var list = pools.getOrDefault(r.userPoolId(), Map.of()).values().stream()
                      .map(u -> UserType.builder().username(u.username).enabled(true)
                          .attributes(u.attrs.entrySet().stream()
                              .map(e -> AttributeType.builder().name(e.getKey()).value(e.getValue()).build())
                              .toList())
                          .build())
                      .toList();
                  yield ListUsersResponse.builder().users(list).build();
                }
                default -> throw new java.lang.UnsupportedOperationException("Unexpected call: " + name);
              };
            }
            throw new java.lang.UnsupportedOperationException("Unexpected call: " + name);
          });
    }
  }

  @BeforeEach void fresh() {
    long t = System.nanoTime();
    String needs = "needs_" + t, inv = "inv_" + t, runs = "runs_" + t;
    db.createTable(needs); db.createTable(inv); db.createTable(runs);
    adminSvc = new AdminService(db.client(), needs, inv, runs);
    adminSvc.createShelter("ORG1", "del", "SH1", "Shelter One", "GENERAL");
    adminSvc.createShelter("ORG1", "del", "SH2", "Shelter Two", "WOMEN");
    adminSvc.createShelter("ORG2", "del", "SH_OTHER", "Other Org Shelter", "GENERAL");

    cogState = new FakeCognito();
    cogState.seed(new PoolUser(ADMIN_POOL, "admin@org1.org", "sub-admin", "ORG1", "ADMIN"));
    cogState.seed(new PoolUser(MAIN_POOL, "vol@org1.org", "sub-vol", "ORG1", "VOLUNTEER"));
    cogState.seed(new PoolUser(MAIN_POOL, "other@org2.org", "sub-other", "ORG2", "VOLUNTEER"));
    adminSvc.createVolunteerRecord("ORG1", "sub-vol", 3, "vol@org1.org");

    lambda = new AdminLambda(adminSvc, cogState.client(), MAIN_POOL, ADMIN_POOL);
  }

  private static APIGatewayProxyRequestEvent adminReq(String method, String body, Map<String, String> query) {
    var rc = new APIGatewayProxyRequestEvent.ProxyRequestContext();
    rc.setAuthorizer(Map.of("claims", Map.of(
        "sub", "sub-admin",
        "custom:orgId", "ORG1",
        "custom:cityId", "del",
        "custom:status", "APPROVED",
        "cognito:groups", List.of("ADMIN"))));
    return new APIGatewayProxyRequestEvent()
        .withResource("/admin/users")
        .withHttpMethod(method)
        .withBody(body)
        .withQueryStringParameters(query)
        .withRequestContext(rc);
  }

  @Test void reassignsUserRoleAndShelterAndClearsShelterOnRoleSwitch() {
    // VOLUNTEER -> SHELTER (SH1)
    var r1 = lambda.handleRequest(adminReq("PATCH",
        "{\"email\":\"vol@org1.org\",\"role\":\"SHELTER\",\"shelterId\":\"SH1\"}", null), null);
    assertEquals(200, r1.getStatusCode());
    var u = cogState.get(MAIN_POOL, "vol@org1.org");
    assertEquals(Set.of("SHELTER"), u.groups);
    assertEquals("SH1", u.attrs.get("custom:shelterId"));

    // SHELTER (SH1) -> SHELTER (SH2)
    var r2 = lambda.handleRequest(adminReq("PATCH",
        "{\"email\":\"vol@org1.org\",\"role\":\"SHELTER\",\"shelterId\":\"SH2\"}", null), null);
    assertEquals(200, r2.getStatusCode());
    assertEquals("SH2", u.attrs.get("custom:shelterId"));

    // SHELTER -> LEAD clears custom:shelterId
    var r3 = lambda.handleRequest(adminReq("PATCH",
        "{\"email\":\"vol@org1.org\",\"role\":\"LEAD\"}", null), null);
    assertEquals(200, r3.getStatusCode());
    assertEquals(Set.of("LEAD"), u.groups);
    assertFalse(u.attrs.containsKey("custom:shelterId"));

    // LEAD -> VOLUNTEER restores/updates VOL# record
    var r4 = lambda.handleRequest(adminReq("PATCH",
        "{\"email\":\"vol@org1.org\",\"role\":\"VOLUNTEER\",\"maxClaims\":6}", null), null);
    assertEquals(200, r4.getStatusCode());
    assertEquals(Set.of("VOLUNTEER"), u.groups);
  }

  @Test void enforcesTenantIsolationAndAdminBoundaryOnPatch() {
    // Cross-org shelter rejected
    var crossShelter = lambda.handleRequest(adminReq("PATCH",
        "{\"email\":\"vol@org1.org\",\"role\":\"SHELTER\",\"shelterId\":\"SH_OTHER\"}", null), null);
    assertEquals(404, crossShelter.getStatusCode());

    // Cross-org user rejected
    var crossUser = lambda.handleRequest(adminReq("PATCH",
        "{\"email\":\"other@org2.org\",\"role\":\"LEAD\"}", null), null);
    assertEquals(404, crossUser.getStatusCode());

    // Promoting main-pool user to ADMIN rejected
    var promote = lambda.handleRequest(adminReq("PATCH",
        "{\"email\":\"vol@org1.org\",\"role\":\"ADMIN\"}", null), null);
    assertEquals(400, promote.getStatusCode());

    // Editing ADMIN user rejected
    var demoteAdmin = lambda.handleRequest(adminReq("PATCH",
        "{\"email\":\"admin@org1.org\",\"role\":\"LEAD\"}", null), null);
    assertEquals(400, demoteAdmin.getStatusCode());
  }

  @Test void deletesOrgUserAndBlocksSelfOrCrossOrgDelete() {
    // Self-delete blocked
    var selfDel = lambda.handleRequest(adminReq("DELETE", null, Map.of("email", "admin@org1.org")), null);
    assertEquals(400, selfDel.getStatusCode());
    assertNotNull(cogState.get(ADMIN_POOL, "admin@org1.org"));

    // Cross-org delete blocked
    var crossDel = lambda.handleRequest(adminReq("DELETE", null, Map.of("email", "other@org2.org")), null);
    assertEquals(404, crossDel.getStatusCode());
    assertNotNull(cogState.get(MAIN_POOL, "other@org2.org"));

    // Valid delete removes Cognito user and idle VOL# record
    var okDel = lambda.handleRequest(adminReq("DELETE", null, Map.of("email", "vol@org1.org")), null);
    assertEquals(200, okDel.getStatusCode());
    assertThrows(UserNotFoundException.class, () -> cogState.get(MAIN_POOL, "vol@org1.org"));
  }

  @Test void listsVolunteerClaimStatsAndFlagsMissingVolRecord() {
    cogState.seed(new PoolUser(MAIN_POOL, "novol@org1.org", "sub-novol", "ORG1", "VOLUNTEER"));
    var res = lambda.handleRequest(adminReq("GET", null, null), null);
    assertEquals(200, res.getStatusCode());
    String body = res.getBody();
    assertTrue(body.contains("\"activeClaims\":0"));
    assertTrue(body.contains("\"maxClaims\":3"));
    assertTrue(body.contains("\"volRecordMissing\":true"));

    // Editing & saving with syncActiveClaims initializes the missing VOL# record cleanly
    var fix = lambda.handleRequest(adminReq("PATCH",
        "{\"email\":\"novol@org1.org\",\"role\":\"VOLUNTEER\",\"maxClaims\":4,\"syncActiveClaims\":true}", null), null);
    assertEquals(200, fix.getStatusCode());
    assertTrue(fix.getBody().contains("\"activeClaims\":0"));
    assertTrue(fix.getBody().contains("\"maxClaims\":4"));
  }
}
