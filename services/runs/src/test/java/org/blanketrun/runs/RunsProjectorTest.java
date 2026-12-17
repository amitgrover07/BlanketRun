package org.blanketrun.runs;
import org.blanketrun.common.LocalDynamo;
import org.blanketrun.common.NeedEventPayload;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class RunsProjectorTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  RunsProjector proj;
  @BeforeEach void fresh() {
    table = "proj_" + System.nanoTime();
    db.createTable(table);
    proj = new RunsProjector(db.client(), table);
  }
  Map<String,AttributeValue> pledge(String needId) {
    return db.client().getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.pledge(needId)).consistentRead(true).build()).item();
  }

  @Test void postedCreatesOpenPledgeWithOrg() {
    proj.apply(new NeedEventPayload(NeedEventPayload.POSTED, "need1", "sh1", "org1", "BLANKET", 25, 0));
    var p = pledge("need1");
    assertEquals("25", p.get("requested").n());
    assertEquals("0", p.get("pledged").n());
    assertEquals("25", p.get("remaining").n());
    assertEquals("OPEN", p.get("status").s());
    assertEquals("org1", p.get("orgId").s());
  }

  @Test void postedIsIdempotent() {
    var e = new NeedEventPayload(NeedEventPayload.POSTED, "need1", "sh1", "org1", "BLANKET", 25, 0);
    proj.apply(e);
    proj.apply(e);   // must not throw or overwrite
    assertEquals("25", pledge("need1").get("remaining").n());
  }

  @Test void changedRecomputesRemaining() {
    proj.apply(new NeedEventPayload(NeedEventPayload.POSTED, "need1", "sh1", "org1", "BLANKET", 25, 0));
    proj.apply(new NeedEventPayload(NeedEventPayload.CHANGED, "need1", "sh1", "org1", "BLANKET", 10, 0));
    var p = pledge("need1");
    assertEquals("10", p.get("requested").n());
    assertEquals("10", p.get("remaining").n());
  }

  @Test void receivedAdjustsReceivedAndRemaining() {
    proj.apply(new NeedEventPayload(NeedEventPayload.POSTED, "need1", "sh1", "org1", "BLANKET", 25, 0));
    proj.apply(new NeedEventPayload(NeedEventPayload.RECEIVED, "need1", "sh1", "org1", "BLANKET", 0, 3));
    var p = pledge("need1");
    assertEquals("3", p.get("received").n());
    assertEquals("22", p.get("remaining").n());
  }

  @Test void cancelledSetsStatus() {
    proj.apply(new NeedEventPayload(NeedEventPayload.POSTED, "need1", "sh1", "org1", "BLANKET", 25, 0));
    proj.apply(new NeedEventPayload(NeedEventPayload.CANCELLED, "need1", "sh1", "org1", "BLANKET", 0, 0));
    assertEquals("CANCELLED", pledge("need1").get("status").s());
  }
}
