package org.blanketrun.needs;

import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.util.*;

import static org.blanketrun.common.Av.*;
import static org.junit.jupiter.api.Assertions.*;

class NeedsQueryServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  NeedsService cmd;
  NeedsQueryService svc;

  @BeforeEach void fresh() {
    table = "needsq_" + System.nanoTime();
    db.createTable(table);
    cmd = new NeedsService(db.client(), table);
    svc = new NeedsQueryService(db.client(), table);
    cmd.applyShelterRegistered("sh1", "org1", "NIGHT_SHELTER", "Night Shelter");
    cmd.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 20, "HIGH"),
                new NeedLine("JACKET", "CHILD", 5, "MEDIUM"))));
  }

  @Test void listsShelterNeedsWithSafeFields() {
    var needs = svc.listByShelter("sh1", "org1");
    assertNotNull(needs);
    assertEquals(2, needs.size());
    var one = needs.get(0);
    assertTrue(one.containsKey("needId"));
    assertTrue(one.containsKey("itemType"));
    assertTrue(one.containsKey("requested"));
    assertEquals("OPEN", one.get("status"));
    assertFalse(one.containsKey("lastEventData"), "outbox columns must not leak");
    assertFalse(one.containsKey("requestId"));
  }

  @Test void crossOrgReadsNotFound() {
    assertNull(svc.listByShelter("sh1", "other-org"));
  }

  @Test void unknownShelterReadsNotFound() {
    assertNull(svc.listByShelter("ghost", "org1"));
  }

  @Test void validShelterNoNeedsReturnsEmptyList() {
    cmd.applyShelterRegistered("sh2", "org1", "DAY_CENTRE", "Day Centre");
    var needs = svc.listByShelter("sh2", "org1");
    assertNotNull(needs);
    assertTrue(needs.isEmpty());
  }
}
