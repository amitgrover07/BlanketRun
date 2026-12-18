package org.blanketrun.needs;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.LocalDynamo;
import org.blanketrun.common.NeedEventPayload;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class NeedsServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  NeedsService svc;
  @BeforeEach void fresh() {
    table = "needs_" + System.nanoTime();
    db.createTable(table);
    svc = new NeedsService(db.client(), table);
  }
  Map<String,AttributeValue> getNeed(String shelterId, String needId) {
    return db.client().getItem(GetItemRequest.builder().tableName(table)
        .key(NeedsKeys.need(shelterId, needId)).consistentRead(true).build()).item();
  }

  @Test void postMultipleLinesCreatesNeedsWithSharedRequestId() {
    var out = svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del", List.of(
        new NeedLine("BLANKET", "ADULT", 25, "TONIGHT"),
        new NeedLine("JACKET", "CHILD", 5, "TONIGHT"))));
    assertEquals(2, out.size());
    assertTrue(out.stream().allMatch(e -> e.type().equals(NeedEventPayload.POSTED)));
    assertTrue(out.stream().anyMatch(e -> e.itemType().equals("BLANKET") && e.requested() == 25));
    assertTrue(out.stream().allMatch(e -> e.orgId().equals("org1")));

    var first = getNeed("sh1", out.get(0).needId());
    assertEquals("OPEN", first.get("status").s());
    assertEquals("org1", first.get("orgId").s());
    String req = first.get("requestId").s();
    var second = getNeed("sh1", out.get(1).needId());
    assertEquals(req, second.get("requestId").s());   // same request groups both needs
  }

  @Test void postWritesOutboxFields() {
    var out = svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 25, "TONIGHT"))));
    var item = getNeed("sh1", out.get(0).needId());
    assertEquals("NeedPosted", item.get("lastEvent").s());
    assertTrue(item.get("lastEventData").s().contains("\"requested\":25"), item.get("lastEventData").s());
  }

  @Test void updateChangesRequestedAndBumpsVersion() {
    var posted = svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 25, "TONIGHT"))));
    String needId = posted.get(0).needId();
    var out = svc.updateNeed(new UpdateNeedCommand("sh1", needId, 10, 1));
    assertEquals(NeedEventPayload.CHANGED, out.get(0).type());
    assertEquals(10, out.get(0).requested());
    assertEquals("10", getNeed("sh1", needId).get("requested").n());
    assertEquals("2", getNeed("sh1", needId).get("version").n());
    assertEquals("NeedChanged", getNeed("sh1", needId).get("lastEvent").s());   // outbox rewritten
  }

  @Test void updateWithStaleVersionIs409() {
    var posted = svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 25, "TONIGHT"))));
    String needId = posted.get(0).needId();
    var ex = assertThrows(ApiError.class,
        () -> svc.updateNeed(new UpdateNeedCommand("sh1", needId, 10, 99)));
    assertEquals(409, ex.status);
  }

  @Test void cancelSetsStatus() {
    var posted = svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 25, "TONIGHT"))));
    String needId = posted.get(0).needId();
    var out = svc.cancelNeed("sh1", needId, 1);
    assertEquals(NeedEventPayload.CANCELLED, out.get(0).type());
    assertEquals("CANCELLED", getNeed("sh1", needId).get("status").s());
  }

  @Test void confirmReceiptIncrementsReceived() {
    var posted = svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 25, "TONIGHT"))));
    String needId = posted.get(0).needId();
    var out = svc.confirmReceipt("sh1", needId, 7);
    assertEquals(NeedEventPayload.RECEIVED, out.get(0).type());
    assertEquals(7, out.get(0).receivedDelta());
    assertEquals("7", getNeed("sh1", needId).get("received").n());
  }
}
