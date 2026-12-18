package org.blanketrun.runs;
import org.blanketrun.common.LocalDynamo;
import org.blanketrun.common.NeedEventPayload;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.*;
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
  static NeedEventPayload posted(int req) {
    return new NeedEventPayload(NeedEventPayload.POSTED, "need1", "sh1", "org1", "BLANKET", req, 0, 1);
  }

  @Test void postedCreatesOpenPledgeWithOrg() {
    proj.apply(posted(25));
    var p = pledge("need1");
    assertEquals("25", p.get("requested").n());
    assertEquals("0", p.get("pledged").n());
    assertEquals("25", p.get("remaining").n());
    assertEquals("OPEN", p.get("status").s());
    assertEquals("org1", p.get("orgId").s());
    assertEquals("1", p.get("needVersion").n());
  }

  @Test void postedIsIdempotent() {
    proj.apply(posted(25));
    proj.apply(posted(25));   // must not throw or overwrite
    assertEquals("25", pledge("need1").get("remaining").n());
  }

  @Test void changedRecomputesRemaining() {
    proj.apply(posted(25));
    proj.apply(new NeedEventPayload(NeedEventPayload.CHANGED, "need1", "sh1", "org1", "BLANKET", 10, 0, 2));
    var p = pledge("need1");
    assertEquals("10", p.get("requested").n());
    assertEquals("10", p.get("remaining").n());
  }

  @Test void receivedAdjustsReceivedAndRemaining() {
    proj.apply(posted(25));
    proj.apply(new NeedEventPayload(NeedEventPayload.RECEIVED, "need1", "sh1", "org1", "BLANKET", 0, 3, 2));
    var p = pledge("need1");
    assertEquals("3", p.get("received").n());
    assertEquals("22", p.get("remaining").n());
  }

  @Test void receivedRedeliveryIsIdempotent() {
    proj.apply(posted(25));
    var rec = new NeedEventPayload(NeedEventPayload.RECEIVED, "need1", "sh1", "org1", "BLANKET", 0, 3, 2);
    proj.apply(rec);
    proj.apply(rec);   // same version redelivered -> must NOT double-apply the delta
    var p = pledge("need1");
    assertEquals("3", p.get("received").n());
    assertEquals("22", p.get("remaining").n());
  }

  @Test void staleChangedIsNoOp() {
    proj.apply(posted(25));
    proj.apply(new NeedEventPayload(NeedEventPayload.CHANGED, "need1", "sh1", "org1", "BLANKET", 10, 0, 3)); // v3 applied
    proj.apply(new NeedEventPayload(NeedEventPayload.CHANGED, "need1", "sh1", "org1", "BLANKET", 99, 0, 2)); // older v2 -> ignored
    assertEquals("10", pledge("need1").get("requested").n());
  }

  @Test void receiptReleasesPledgeKeepingRemainingExact() {
    proj.apply(posted(10));
    // simulate a claim of all 10 (pledged in transit, remaining 0)
    db.client().updateItem(UpdateItemRequest.builder().tableName(table).key(RunsKeys.pledge("need1"))
        .updateExpression("SET pledged = :p, remaining = :r")
        .expressionAttributeValues(Map.of(":p", n(10), ":r", n(0))).build());
    // deliver all 10 -> pledged converts to received, remaining stays 0 (not -10)
    proj.apply(new NeedEventPayload(NeedEventPayload.RECEIVED, "need1", "sh1", "org1", "BLANKET", 0, 10, 2));
    var p = pledge("need1");
    assertEquals("0", p.get("pledged").n());
    assertEquals("10", p.get("received").n());
    assertEquals("0", p.get("remaining").n());
  }

  @Test void cancelledSetsStatus() {
    proj.apply(posted(25));
    proj.apply(new NeedEventPayload(NeedEventPayload.CANCELLED, "need1", "sh1", "org1", "BLANKET", 0, 0, 2));
    assertEquals("CANCELLED", pledge("need1").get("status").s());
  }
}
