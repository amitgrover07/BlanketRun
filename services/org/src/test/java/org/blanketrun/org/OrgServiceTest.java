package org.blanketrun.org;
import org.blanketrun.common.LocalDynamo;
import org.blanketrun.common.UserEventPayload;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class OrgServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  OrgService svc;
  @BeforeEach void fresh() {
    table = "org_" + System.nanoTime();
    db.createTable(table);
    svc = new OrgService(db.client(), table);
  }
  Map<String,AttributeValue> get(Map<String,AttributeValue> key) {
    return db.client().getItem(GetItemRequest.builder().tableName(table).key(key).consistentRead(true).build()).item();
  }

  @Test void approveUserRecordsAndEmits() {
    var out = svc.approveUser(new ApproveUserCommand("u1", "org1", "VOLUNTEER", 2));
    assertEquals(1, out.size());
    var e = out.get(0);
    assertEquals(UserEventPayload.APPROVED, e.type());
    assertEquals("u1", e.userId());
    assertEquals("org1", e.orgId());
    assertEquals(2, e.maxClaims());

    var item = get(OrgKeys.user("u1"));
    assertEquals("APPROVED", item.get("status").s());
    assertEquals("VOLUNTEER", item.get("role").s());
    assertEquals("org1", item.get("orgId").s());
  }

  @Test void writesOutboxFields() {
    svc.approveUser(new ApproveUserCommand("u1", "org1", "VOLUNTEER", 2));
    assertEquals("UserApproved", get(OrgKeys.user("u1")).get("lastEvent").s());
    svc.registerShelter(new RegisterShelterCommand("s9", "org1", "Women's Home", "WOMEN"));
    var sh = get(OrgKeys.shelter("s9"));
    assertEquals("ShelterRegistered", sh.get("lastEvent").s());
    assertTrue(sh.get("lastEventData").s().contains("\"type\":\"WOMEN\""), sh.get("lastEventData").s());
  }

  @Test void registerPointPersists() {
    String id = svc.registerPoint(new RegisterPointCommand("p1", "org1", "Lajpat RWA", "LN"));
    assertEquals("p1", id);
    var item = get(OrgKeys.point("p1"));
    assertEquals("org1", item.get("orgId").s());
    assertEquals("LN", item.get("pointCode").s());
    assertEquals("Lajpat RWA", item.get("name").s());
  }

  @Test void duplicateWritesAreRejected() {
    svc.approveUser(new ApproveUserCommand("u1", "org1", "VOLUNTEER", 2));
    var ex = assertThrows(org.blanketrun.common.ApiError.class,
        () -> svc.approveUser(new ApproveUserCommand("u1", "org2", "VOLUNTEER", 9)));  // hijack attempt
    assertEquals(409, ex.status);
    assertEquals("org1", get(OrgKeys.user("u1")).get("orgId").s());   // original org preserved

    svc.registerPoint(new RegisterPointCommand("p1", "org1", "A", "LN"));
    assertEquals(409, assertThrows(org.blanketrun.common.ApiError.class,
        () -> svc.registerPoint(new RegisterPointCommand("p1", "org2", "B", "XX"))).status);
  }

  @Test void registerShelterPersists() {
    String id = svc.registerShelter(new RegisterShelterCommand("s1", "org1", "Kashmere Gate", "MEN"));
    assertEquals("s1", id);
    var item = get(OrgKeys.shelter("s1"));
    assertEquals("MEN", item.get("type").s());
    assertEquals("org1", item.get("orgId").s());
  }
}
