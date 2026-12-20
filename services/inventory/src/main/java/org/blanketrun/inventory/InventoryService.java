package org.blanketrun.inventory;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.BundleEventPayload;
import org.blanketrun.common.EventJson;
import org.blanketrun.common.Ulid;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import static org.blanketrun.common.Av.*;

public class InventoryService {
  private static final SecureRandom RAND = new SecureRandom();
  private final DynamoDbClient ddb;
  private final String table;

  public InventoryService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public record PointInfo(String orgId, String pointCode) {}

  /** Point from the local registry copy, or null if unknown (for the IDOR guard + authoritative pointCode). */
  public PointInfo pointInfo(String pointId) {
    var item = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(InventoryKeys.point(pointId)).consistentRead(true).build()).item();
    if (item == null || item.isEmpty() || item.get("orgId") == null) return null;
    return new PointInfo(item.get("orgId").s(),
        item.get("pointCode") != null ? item.get("pointCode").s() : "");
  }

  /** Project a CollectionPointRegistered event into the local point copy (idempotent upsert). */
  public void applyPointRegistered(String pointId, String orgId, String name, String pointCode) {
    ddb.putItem(PutItemRequest.builder().tableName(table).item(Map.ofEntries(
        Map.entry("PK", s("POINT#" + pointId)), Map.entry("SK", s("META")),
        Map.entry("orgId", s(orgId)), Map.entry("name", s(name)), Map.entry("pointCode", s(pointCode)))).build());
  }

  public List<BundleEventPayload> createBundle(CreateBundleCommand cmd) {
    String bundleId = "b_" + Ulid.next();
    String code = cmd.pointCode() + "-" + String.format("%04d", RAND.nextInt(10000));
    int qtyTotal = cmd.lines().stream().mapToInt(BundleLine::qty).sum();
    String now = Instant.now().toString();

    var items = new ArrayList<AttributeValue>();
    var summaryParts = new ArrayList<String>();
    var typeSet = new LinkedHashSet<String>();
    for (BundleLine l : cmd.lines()) {
      items.add(AttributeValue.fromM(Map.of(
          "type", s(l.itemType()), "size", s(l.size()), "qty", n(l.qty()))));
      typeSet.add(l.itemType());
      String sz = (l.size() == null || l.size().isBlank()) ? "" : " (" + l.size() + ")";
      summaryParts.add(l.itemType() + sz + " x" + l.qty());
    }
    String itemsSummary = String.join(", ", summaryParts);
    String itemTypes = String.join(",", typeSet);
    var payload = new BundleEventPayload(BundleEventPayload.CREATED, bundleId,
        cmd.orgId(), cmd.pointId(), qtyTotal, 1, code, itemsSummary, itemTypes);
    // Transactional outbox (architecture §4): event fields ride on the same write.
    ddb.putItem(PutItemRequest.builder().tableName(table).item(Map.ofEntries(
        Map.entry("PK", s("POINT#" + cmd.pointId())), Map.entry("SK", s("BUNDLE#" + bundleId)),
        Map.entry("code", s(code)), Map.entry("orgId", s(cmd.orgId())), Map.entry("cityId", s(cmd.cityId())),
        Map.entry("pointId", s(cmd.pointId())), Map.entry("items", AttributeValue.fromL(items)),
        Map.entry("itemTypes", s(itemTypes)),
        Map.entry("qtyTotal", n(qtyTotal)), Map.entry("physicalStatus", s("AT_POINT")),
        Map.entry("version", n(1)), Map.entry("createdAt", s(now)), Map.entry("updatedAt", s(now)),
        Map.entry("lastEvent", s(BundleEventPayload.CREATED)),
        Map.entry("lastEventData", s(EventJson.data(payload))))).build());

    return List.of(payload);
  }

  public List<Map<String, Object>> listPoints(String orgId) {
    var res = ddb.scan(ScanRequest.builder().tableName(table)
        .filterExpression("begins_with(PK, :p) AND SK = :m AND orgId = :o")
        .expressionAttributeValues(Map.of(":p", s("POINT#"), ":m", s("META"), ":o", s(orgId)))
        .build());
    var out = new ArrayList<Map<String, Object>>();
    for (var item : res.items()) {
      var o = new LinkedHashMap<String, Object>();
      o.put("pointId", item.get("PK").s().substring("POINT#".length()));
      if (item.get("name") != null) o.put("name", item.get("name").s());
      if (item.get("pointCode") != null) o.put("pointCode", item.get("pointCode").s());
      if (item.get("cityId") != null) o.put("cityId", item.get("cityId").s());
      out.add(o);
    }
    out.sort(Comparator.comparing(m -> String.valueOf(m.get("pointId"))));
    return out;
  }

  public int currentBundleVersion(String pointId, String bundleId, String orgId) {
    var cur = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(InventoryKeys.bundle(pointId, bundleId)).consistentRead(true).build()).item();
    if (cur == null || cur.isEmpty()) throw new ApiError(404, "BUNDLE_NOT_FOUND", "Bundle not found at point");
    if (cur.get("orgId") == null || !orgId.equals(cur.get("orgId").s()))
      throw new ApiError(403, "FORBIDDEN", "Different organisation");
    String phys = cur.get("physicalStatus") != null ? cur.get("physicalStatus").s() : "";
    if (!"AT_POINT".equals(phys))
      throw new ApiError(409, "CANNOT_VOID", "Bundle is not in AT_POINT state (" + phys + ")");
    return cur.get("version") != null ? Integer.parseInt(cur.get("version").n()) : 1;
  }

  public List<BundleEventPayload> voidBundle(String pointId, String bundleId, String reason, int expectedVersion) {
    var cur = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(InventoryKeys.bundle(pointId, bundleId)).consistentRead(true).build()).item();
    if (cur == null || cur.isEmpty()) throw new ApiError(409, "STALE_BUNDLE", "Bundle was modified; reload and retry");
    String orgId = cur.get("orgId") != null ? cur.get("orgId").s() : null;
    int qtyTotal = cur.get("qtyTotal") != null ? Integer.parseInt(cur.get("qtyTotal").n()) : 0;
    int newVer = expectedVersion + 1;
    var pre = new BundleEventPayload(BundleEventPayload.VOIDED, bundleId, orgId, pointId, qtyTotal, newVer);
    var updated = applyVersioned(pointId, bundleId, expectedVersion,
        "SET physicalStatus = :v, voidReason = :r, updatedAt = :t, version = version + :one, lastEvent = :le, lastEventData = :led",
        Map.of(":v", s("VOID"), ":r", s(reason), ":t", s(Instant.now().toString()), ":one", n(1),
            ":le", s(BundleEventPayload.VOIDED), ":led", s(EventJson.data(pre))));
    return List.of(new BundleEventPayload(BundleEventPayload.VOIDED, bundleId,
        updated.get("orgId").s(), pointId, Integer.parseInt(updated.get("qtyTotal").n()),
        Integer.parseInt(updated.get("version").n())));
  }

  public List<BundleEventPayload> adjustBundle(AdjustBundleCommand cmd) {
    var cur = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(InventoryKeys.bundle(cmd.pointId(), cmd.bundleId())).consistentRead(true).build()).item();
    if (cur == null || cur.isEmpty()) throw new ApiError(409, "STALE_BUNDLE", "Bundle was modified; reload and retry");
    String orgId = cur.get("orgId") != null ? cur.get("orgId").s() : null;
    int newVer = cmd.expectedVersion() + 1;
    var pre = new BundleEventPayload(BundleEventPayload.ADJUSTED, cmd.bundleId(), orgId, cmd.pointId(), cmd.newQtyTotal(), newVer);
    var updated = applyVersioned(cmd.pointId(), cmd.bundleId(), cmd.expectedVersion(),
        "SET qtyTotal = :q, updatedAt = :t, version = version + :one, lastEvent = :le, lastEventData = :led",
        Map.of(":q", n(cmd.newQtyTotal()), ":t", s(Instant.now().toString()), ":one", n(1),
            ":le", s(BundleEventPayload.ADJUSTED), ":led", s(EventJson.data(pre))));
    return List.of(new BundleEventPayload(BundleEventPayload.ADJUSTED, cmd.bundleId(),
        updated.get("orgId").s(), cmd.pointId(), Integer.parseInt(updated.get("qtyTotal").n()),
        Integer.parseInt(updated.get("version").n())));
  }

  public Map<String, Integer> getStock(String pointId) {
    var res = ddb.query(QueryRequest.builder().tableName(table)
        .keyConditionExpression("PK = :p AND begins_with(SK, :b)")
        .expressionAttributeValues(Map.of(":p", s(InventoryKeys.pointPk(pointId)), ":b", s("BUNDLE#")))
        .build());
    var stock = new HashMap<String, Integer>();
    for (var item : res.items()) {
      // Only bundles physically still at the point count as available stock
      // (exclude VOID / IN_TRANSIT / DELIVERED).
      if (!"AT_POINT".equals(item.getOrDefault("physicalStatus", s("")).s())) continue;
      var items = item.get("items");
      if (items == null) continue;
      for (var m : items.l()) {
        String type = m.m().get("type").s();
        int qty = Integer.parseInt(m.m().get("qty").n());
        stock.merge(type, qty, Integer::sum);
      }
    }
    return stock;
  }

  private Map<String, AttributeValue> applyVersioned(String pointId, String bundleId, int expectedVersion,
      String setExpr, Map<String, AttributeValue> values) {
    var vals = new HashMap<>(values);
    vals.put(":ver", n(expectedVersion));
    try {
      return ddb.updateItem(UpdateItemRequest.builder().tableName(table)
          .key(InventoryKeys.bundle(pointId, bundleId))
          .updateExpression(setExpr)
          .conditionExpression("version = :ver")
          .expressionAttributeValues(vals)
          .returnValues(ReturnValue.ALL_NEW).build()).attributes();
    } catch (ConditionalCheckFailedException e) {
      throw new ApiError(409, "STALE_BUNDLE", "Bundle was modified; reload and retry");
    }
  }
}
