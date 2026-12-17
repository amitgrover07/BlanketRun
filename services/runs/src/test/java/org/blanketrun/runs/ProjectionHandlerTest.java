package org.blanketrun.runs;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ProjectionHandlerTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  ProjectionHandler handler;
  @BeforeEach void fresh() {
    table = "ph_" + System.nanoTime();
    db.createTable(table);
    handler = new ProjectionHandler(new RunsProjector(db.client(), table));
  }
  Map<String,AttributeValue> get(Map<String,AttributeValue> k) {
    return db.client().getItem(GetItemRequest.builder().tableName(table).key(k).consistentRead(true).build()).item();
  }

  @Test void projectsNeedPostedFromEventJson() {
    String detail = "{\"orgId\":\"org1\",\"data\":{\"type\":\"NeedPosted\",\"needId\":\"need1\","
        + "\"shelterId\":\"sh1\",\"orgId\":\"org1\",\"itemType\":\"BLANKET\",\"requested\":25,"
        + "\"receivedDelta\":0,\"version\":1}}";
    handler.handle("NeedPosted", detail);
    var p = get(RunsKeys.pledge("need1"));
    assertEquals("25", p.get("remaining").n());
    assertEquals("org1", p.get("orgId").s());
  }

  @Test void projectsBundleCreatedFromEventJson() {
    String detail = "{\"orgId\":\"org1\",\"data\":{\"type\":\"BundleCreated\",\"bundleId\":\"b1\","
        + "\"orgId\":\"org1\",\"pointId\":\"p1\",\"qtyTotal\":10,\"version\":1}}";
    handler.handle("BundleCreated", detail);
    var a = get(RunsKeys.alloc("b1"));
    assertEquals("AVAILABLE", a.get("status").s());
    assertEquals("10", a.get("qtyTotal").n());
  }

  @Test void unknownDetailTypeIsNoOp() {
    assertDoesNotThrow(() -> handler.handle("SomethingElse", "{\"data\":{}}"));
  }
}
