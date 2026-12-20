package org.blanketrun.org;

import org.blanketrun.common.ApiError;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.blanketrun.common.Av.*;

/**
 * Admin provisioning writes to the registry copies the services actually read:
 *   - shelter  -> NeedsTable  (PK SHELTER#id)   : lets a SHELTER user post/list needs
 *   - point    -> InventoryTable (PK POINT#id)  : lets a LEAD create bundles there
 *   - volunteer VOL# -> RunsTable (PK VOL#sub)  : lets a VOLUNTEER claim
 *
 * In production these copies are projected from Org domain events (ShelterRegistered /
 * CollectionPointRegistered / UserApproved). Until that projection path is wired, the admin console
 * writes them directly so the system is self-serve from the UI. Every write is create-only
 * (attribute_not_exists) so a second create can't hijack an existing tenant's entry, and every list
 * is scoped to the caller-admin's own orgId.
 */
public class AdminService {
  private final DynamoDbClient ddb;
  private final String needsTable, invTable, runsTable;

  public AdminService(DynamoDbClient ddb, String needsTable, String invTable, String runsTable) {
    this.ddb = ddb; this.needsTable = needsTable; this.invTable = invTable; this.runsTable = runsTable;
  }

  public void createShelter(String orgId, String cityId, String shelterId, String name, String type) {
    putNew(needsTable, "SHELTER#" + shelterId, Map.ofEntries(
        Map.entry("orgId", s(orgId)), Map.entry("cityId", s(cityId)),
        Map.entry("name", s(name)), Map.entry("type", s(type)),
        Map.entry("addressVisibility", s("CLAIM_ONLY"))), "SHELTER_EXISTS");
  }

  public void createPoint(String orgId, String cityId, String pointId, String name, String pointCode) {
    putNew(invTable, "POINT#" + pointId, Map.ofEntries(
        Map.entry("orgId", s(orgId)), Map.entry("cityId", s(cityId)),
        Map.entry("name", s(name)), Map.entry("pointCode", s(pointCode))), "POINT_EXISTS");
  }

  /** VOL# record for a volunteer, keyed by their Cognito sub. maxClaims bounds concurrent claims. */
  public void createVolunteerRecord(String orgId, String sub, int maxClaims) {
    createVolunteerRecord(orgId, sub, maxClaims, null);
  }

  public void createVolunteerRecord(String orgId, String sub, int maxClaims, String email) {
    var attrs = new java.util.HashMap<String, AttributeValue>(Map.ofEntries(
        Map.entry("orgId", s(orgId)), Map.entry("activeClaims", n(0)),
        Map.entry("maxClaims", n(maxClaims))));
    if (email != null && !email.isBlank()) attrs.put("email", s(email));
    putNew(runsTable, "VOL#" + sub, attrs, "VOL_EXISTS");
  }

  public record VolStats(int activeClaims, int maxClaims) {}

  /**
   * Ensure a VOL# record exists for a user assigned to VOLUNTEER, or update maxClaims/email on an
   * existing record without clobbering their activeClaims counter unless syncActiveClaims is true.
   */
  public void upsertVolunteerRecord(String orgId, String sub, int maxClaims, String email) {
    upsertVolunteerRecord(orgId, sub, maxClaims, email, false);
  }

  public VolStats upsertVolunteerRecord(String orgId, String sub, int maxClaims, String email, boolean syncActiveClaims) {
    var key = Map.of("PK", s("VOL#" + sub), "SK", s("META"));
    var existing = ddb.getItem(GetItemRequest.builder().tableName(runsTable).consistentRead(true).key(key).build());
    if (!existing.hasItem() || existing.item().isEmpty()) {
      createVolunteerRecord(orgId, sub, maxClaims, email);
      if (!syncActiveClaims) return new VolStats(0, maxClaims);
      int actual = countActiveRuns(orgId, sub);
      if (actual != 0) {
        ddb.updateItem(UpdateItemRequest.builder().tableName(runsTable).key(key)
            .updateExpression("SET activeClaims = :a")
            .conditionExpression("orgId = :o")
            .expressionAttributeValues(Map.of(":a", n(actual), ":o", s(orgId)))
            .build());
      }
      return new VolStats(actual, maxClaims);
    }
    var curOrg = existing.item().get("orgId");
    if (curOrg == null || !orgId.equals(curOrg.s())) {
      throw new ApiError(403, "FORBIDDEN", "Volunteer record belongs to another org");
    }
    int curActive = existing.item().get("activeClaims") != null
        ? Integer.parseInt(existing.item().get("activeClaims").n()) : 0;
    boolean hasEmail = email != null && !email.isBlank();
    var vals = new java.util.HashMap<String, AttributeValue>();
    vals.put(":o", s(orgId));
    vals.put(":m", n(maxClaims));
    StringBuilder expr = new StringBuilder("SET maxClaims = :m");
    if (syncActiveClaims) {
      curActive = countActiveRuns(orgId, sub);
      vals.put(":a", n(curActive));
      expr.append(", activeClaims = :a");
    }
    if (hasEmail) {
      vals.put(":e", s(email));
      expr.append(", email = :e");
    }
    ddb.updateItem(UpdateItemRequest.builder().tableName(runsTable).key(key)
        .updateExpression(expr.toString())
        .conditionExpression("orgId = :o")
        .expressionAttributeValues(vals)
        .build());
    return new VolStats(curActive, maxClaims);
  }

  /** Scan all VOL#<sub> records for this org to show activeClaims/maxClaims in the Admin console. */
  public Map<String, VolStats> listVolunteerStats(String orgId) {
    var out = new LinkedHashMap<String, VolStats>();
    Map<String, AttributeValue> last = null;
    do {
      var req = ScanRequest.builder().tableName(runsTable)
          .filterExpression("begins_with(PK, :p) AND SK = :m AND orgId = :o")
          .expressionAttributeValues(Map.of(":p", s("VOL#"), ":m", s("META"), ":o", s(orgId)));
      if (last != null) req.exclusiveStartKey(last);
      var res = ddb.scan(req.build());
      for (var item : res.items()) {
        String sub = item.get("PK").s().substring("VOL#".length());
        int active = item.get("activeClaims") != null ? Integer.parseInt(item.get("activeClaims").n()) : 0;
        int max = item.get("maxClaims") != null ? Integer.parseInt(item.get("maxClaims").n()) : 3;
        out.put(sub, new VolStats(active, max));
      }
      last = res.hasLastEvaluatedKey() ? res.lastEvaluatedKey() : null;
    } while (last != null);
    return out;
  }

  /** Count real active RUN# items (CLAIMED, PICKED_UP, REDIRECTED) for a volunteer via GSI1. */
  int countActiveRuns(String orgId, String sub) {
    var res = ddb.query(QueryRequest.builder().tableName(runsTable)
        .indexName("GSI1")
        .keyConditionExpression("GSI1PK = :pk")
        .expressionAttributeValues(Map.of(":pk", s("VOL#" + sub)))
        .build());
    int count = 0;
    for (var item : res.items()) {
      var pk = item.get("PK");
      if (pk == null || !pk.s().startsWith("RUN#")) continue;
      var o = item.get("orgId");
      if (o == null || !orgId.equals(o.s())) continue;
      var st = item.get("state");
      if (st != null && ("CLAIMED".equals(st.s()) || "PICKED_UP".equals(st.s()) || "REDIRECTED".equals(st.s()))) {
        count++;
      }
    }
    return count;
  }

  /**
   * Remove VOL#<sub> only when activeClaims == 0. If the user still has active leases, keep the
   * record so ExpireService/ReleaseService can decrement activeClaims without failing.
   */
  public boolean deleteVolunteerIfIdle(String sub, String orgId) {
    if (sub == null || sub.isBlank() || orgId == null || orgId.isBlank()) return false;
    var key = Map.of("PK", s("VOL#" + sub), "SK", s("META"));
    var existing = ddb.getItem(GetItemRequest.builder().tableName(runsTable).consistentRead(true).key(key).build());
    if (!existing.hasItem() || existing.item().isEmpty()) return false;
    var curOrg = existing.item().get("orgId");
    if (curOrg == null || !orgId.equals(curOrg.s())) return false;
    try {
      ddb.deleteItem(DeleteItemRequest.builder().tableName(runsTable).key(key)
          .conditionExpression("orgId = :o AND activeClaims = :z")
          .expressionAttributeValues(Map.of(":o", s(orgId), ":z", n(0)))
          .build());
      return true;
    } catch (ConditionalCheckFailedException e) {
      return false;
    }
  }

  /**
   * orgId that owns SHELTER#shelterId/META, or null if no such shelter exists. Consistent read so a
   * shelter created moments earlier is visible. Used to reject binding a SHELTER user to a shelter
   * that belongs to another tenant (or does not exist) - a cross-tenant IDOR guard.
   */
  public String shelterOrg(String shelterId) {
    var res = ddb.getItem(GetItemRequest.builder().tableName(needsTable).consistentRead(true)
        .key(Map.of("PK", s("SHELTER#" + shelterId), "SK", s("META"))).build());
    if (!res.hasItem() || res.item().isEmpty()) return null;
    var v = res.item().get("orgId");
    return v == null ? null : v.s();
  }

  public List<Map<String, Object>> listShelters(String orgId) {
    return listRegistry(needsTable, "SHELTER#", orgId, item -> {
      var o = new LinkedHashMap<String, Object>();
      o.put("shelterId", item.get("PK").s().substring("SHELTER#".length()));
      str(o, "name", item); str(o, "type", item); str(o, "cityId", item);
      return o;
    });
  }

  public List<Map<String, Object>> listPoints(String orgId) {
    return listRegistry(invTable, "POINT#", orgId, item -> {
      var o = new LinkedHashMap<String, Object>();
      o.put("pointId", item.get("PK").s().substring("POINT#".length()));
      str(o, "name", item); str(o, "pointCode", item); str(o, "cityId", item);
      return o;
    });
  }

  // --- helpers ---

  private interface Row { Map<String, Object> of(Map<String, AttributeValue> item); }

  private List<Map<String, Object>> listRegistry(String table, String prefix, String orgId, Row row) {
    var res = ddb.scan(ScanRequest.builder().tableName(table)
        .filterExpression("begins_with(PK, :p) AND SK = :m AND orgId = :o")
        .expressionAttributeValues(Map.of(":p", s(prefix), ":m", s("META"), ":o", s(orgId)))
        .build());
    var out = new ArrayList<Map<String, Object>>();
    for (var item : res.items()) out.add(row.of(item));
    return out;
  }

  private void putNew(String table, String pk, Map<String, AttributeValue> attrs, String existsCode) {
    var item = new java.util.HashMap<String, AttributeValue>(attrs);
    item.put("PK", s(pk));
    item.put("SK", s("META"));
    item.put("version", n(1));
    try {
      ddb.putItem(PutItemRequest.builder().tableName(table).item(item)
          .conditionExpression("attribute_not_exists(PK)").build());
    } catch (ConditionalCheckFailedException e) {
      throw new ApiError(409, existsCode, "Already exists");
    }
  }

  private static void str(Map<String, Object> o, String k, Map<String, AttributeValue> item) {
    var v = item.get(k);
    if (v != null && v.s() != null) o.put(k, v.s());
  }
}
