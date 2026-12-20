package org.blanketrun.needs;

import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** GET /needs/open read model: org/city scope + urgency-then-time ordering via GSI1. */
class NeedsOpenQueryServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  NeedsService svc;
  NeedsOpenQueryService q;
  @BeforeEach void fresh() {
    table = "needs_" + System.nanoTime();
    db.createTable(table);
    svc = new NeedsService(db.client(), table);
    q = new NeedsOpenQueryService(db.client(), table);
  }

  @Test void ordersByUrgencyThenTime() throws Exception {
    // Post out of priority order; expect TONIGHT first, then 48H, then WEEK.
    svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del", List.of(new NeedLine("BLANKET", "ADULT", 5, "WEEK"))));
    Thread.sleep(2);
    svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del", List.of(new NeedLine("JACKET", "ADULT", 5, "TONIGHT"))));
    Thread.sleep(2);
    svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del", List.of(new NeedLine("SOCKS", "ADULT", 5, "48H"))));

    var open = q.listOpen("org1", "del");
    assertEquals(3, open.size());
    assertEquals("TONIGHT", open.get(0).get("urgency"));
    assertEquals("48H", open.get(1).get("urgency"));
    assertEquals("WEEK", open.get(2).get("urgency"));
    // projection carries client-safe fields incl. needId + shelterId
    assertNotNull(open.get(0).get("needId"));
    assertEquals("sh1", open.get(0).get("shelterId"));
  }

  @Test void scopedByOrgAndCity() {
    svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del", List.of(new NeedLine("BLANKET", "ADULT", 5, "TONIGHT"))));
    svc.postNeeds(new PostNeedsCommand("sh2", "org2", "del", List.of(new NeedLine("BLANKET", "ADULT", 5, "TONIGHT"))));
    svc.postNeeds(new PostNeedsCommand("sh3", "org1", "mum", List.of(new NeedLine("BLANKET", "ADULT", 5, "TONIGHT"))));

    var open = q.listOpen("org1", "del");
    assertEquals(1, open.size());
    assertEquals("sh1", open.get(0).get("shelterId"));
  }

  @Test void cancelledNeedLeavesTheOpenBoard() {
    var posted = svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 5, "TONIGHT"))));
    assertEquals(1, q.listOpen("org1", "del").size());
    svc.cancelNeed("sh1", posted.get(0).needId(), 1);
    assertEquals(0, q.listOpen("org1", "del").size());
  }

  @Test void confirmReceiptRaisesReceivedAndStaysOpen() {
    var posted = svc.postNeeds(new PostNeedsCommand("sh1", "org1", "del",
        List.of(new NeedLine("BLANKET", "ADULT", 10, "TONIGHT"))));
    String needId = posted.get(0).needId();
    svc.confirmReceipt("sh1", needId, 4);

    var open = q.listOpen("org1", "del");
    assertEquals(1, open.size());
    assertEquals(4, open.get(0).get("received"));   // received reflected on the board
    assertEquals("OPEN", open.get(0).get("status")); // still open until cancelled
  }

  @Test void emptyWhenNoOpenNeeds() {
    assertEquals(List.of(), q.listOpen("org1", "del"));
    assertEquals(Map.of().size(), 0); // sanity
  }
}
