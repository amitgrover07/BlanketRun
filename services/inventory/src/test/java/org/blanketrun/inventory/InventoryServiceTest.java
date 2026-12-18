package org.blanketrun.inventory;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.BundleEventPayload;
import org.blanketrun.common.LocalDynamo;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class InventoryServiceTest {
  static LocalDynamo db;
  @BeforeAll static void up() { db = LocalDynamo.start(); }
  @AfterAll static void down() { db.stop(); }

  String table;
  InventoryService svc;
  @BeforeEach void fresh() {
    table = "inv_" + System.nanoTime();
    db.createTable(table);
    svc = new InventoryService(db.client(), table);
  }
  Map<String,AttributeValue> getBundle(String pointId, String bundleId) {
    return db.client().getItem(GetItemRequest.builder().tableName(table)
        .key(InventoryKeys.bundle(pointId, bundleId)).consistentRead(true).build()).item();
  }

  @Test void createBundleSumsQtyAndAssignsCode() {
    var out = svc.createBundle(new CreateBundleCommand("p1", "LN", "org1", List.of(
        new BundleLine("BLANKET", "ADULT", 10), new BundleLine("JACKET", "CHILD", 5))));
    assertEquals(1, out.size());
    var e = out.get(0);
    assertEquals(BundleEventPayload.CREATED, e.type());
    assertEquals(15, e.qtyTotal());
    assertEquals("org1", e.orgId());
    assertEquals("p1", e.pointId());

    var item = getBundle("p1", e.bundleId());
    assertEquals("AT_POINT", item.get("physicalStatus").s());
    assertTrue(item.get("code").s().matches("^LN-\\d{4}$"), item.get("code").s());
    assertEquals("15", item.get("qtyTotal").n());
  }

  @Test void createWritesOutboxFields() {
    var out = svc.createBundle(new CreateBundleCommand("p1", "LN", "org1",
        List.of(new BundleLine("BLANKET", "ADULT", 10))));
    var item = getBundle("p1", out.get(0).bundleId());
    assertEquals("BundleCreated", item.get("lastEvent").s());
    assertTrue(item.get("lastEventData").s().contains("\"qtyTotal\":10"), item.get("lastEventData").s());
  }

  @Test void voidSetsStatusAndEmits() {
    var created = svc.createBundle(new CreateBundleCommand("p1", "LN", "org1",
        List.of(new BundleLine("BLANKET", "ADULT", 10))));
    String bundleId = created.get(0).bundleId();
    var out = svc.voidBundle("p1", bundleId, "DAMAGED", 1);
    assertEquals(BundleEventPayload.VOIDED, out.get(0).type());
    assertEquals("VOID", getBundle("p1", bundleId).get("physicalStatus").s());
    assertEquals("BundleVoided", getBundle("p1", bundleId).get("lastEvent").s());   // outbox rewritten
  }

  @Test void voidWithStaleVersionIs409() {
    var created = svc.createBundle(new CreateBundleCommand("p1", "LN", "org1",
        List.of(new BundleLine("BLANKET", "ADULT", 10))));
    String bundleId = created.get(0).bundleId();
    var ex = assertThrows(ApiError.class, () -> svc.voidBundle("p1", bundleId, "X", 99));
    assertEquals(409, ex.status);
  }

  @Test void adjustUpdatesQtyTotal() {
    var created = svc.createBundle(new CreateBundleCommand("p1", "LN", "org1",
        List.of(new BundleLine("BLANKET", "ADULT", 10))));
    String bundleId = created.get(0).bundleId();
    var out = svc.adjustBundle(new AdjustBundleCommand("p1", bundleId, 8, 1));
    assertEquals(BundleEventPayload.ADJUSTED, out.get(0).type());
    assertEquals(8, out.get(0).qtyTotal());
    assertEquals("8", getBundle("p1", bundleId).get("qtyTotal").n());
  }

  @Test void getStockSumsByItemTypeExcludingVoid() {
    svc.createBundle(new CreateBundleCommand("p1", "LN", "org1", List.of(
        new BundleLine("BLANKET", "ADULT", 10), new BundleLine("JACKET", "CHILD", 5))));
    var toVoid = svc.createBundle(new CreateBundleCommand("p1", "LN", "org1",
        List.of(new BundleLine("BLANKET", "ADULT", 7))));
    svc.voidBundle("p1", toVoid.get(0).bundleId(), "DAMAGED", 1);

    var stock = svc.getStock("p1");
    assertEquals(10, stock.get("BLANKET"));   // voided 7 excluded
    assertEquals(5, stock.get("JACKET"));
  }
}
