package org.blanketrun.needs;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.blanketrun.common.Av.s;

/**
 * Read model for a shelter's needs (shelter dashboard). Org-scoped: the shelter must belong to the
 * caller's org (via the local shelter registry copy) or the read is not-found — the same IDOR guard
 * the command side uses. Returns only client-safe fields (no outbox columns, no requestId).
 *
 * <p>Note: finer per-shelter authorization (a shelter user seeing only their own shelter) needs a
 * shelterId claim in the JWT, which the token does not yet carry; org scope is the enforced boundary.
 */
public class NeedsQueryService {
  private static final List<String> SAFE = List.of(
      "itemType", "size", "urgency", "status", "shelterId", "createdAt", "updatedAt");

  private final DynamoDbClient ddb;
  private final String table;
  private final String runsTable;

  public NeedsQueryService(DynamoDbClient ddb, String table) { this(ddb, table, null); }

  public NeedsQueryService(DynamoDbClient ddb, String table, String runsTable) {
    this.ddb = ddb; this.table = table; this.runsTable = runsTable;
  }

  /** @return safe need projections, or {@code null} if the shelter is unknown or in another org. */
  public List<Map<String, Object>> listByShelter(String shelterId, String callerOrgId) {
    var shelter = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(NeedsKeys.shelter(shelterId)).consistentRead(true).build()).item();
    if (shelter == null || shelter.isEmpty() || shelter.get("orgId") == null
        || !callerOrgId.equals(shelter.get("orgId").s())) {
      return null;
    }
    var res = ddb.query(QueryRequest.builder().tableName(table)
        .keyConditionExpression("PK = :pk AND begins_with(SK, :sk)")
        .expressionAttributeValues(Map.of(":pk", s("SHELTER#" + shelterId), ":sk", s("NEED#")))
        .build());
    var out = new ArrayList<Map<String, Object>>();
    for (var item : res.items()) out.add(project(item));
    NeedPledgeEnricher.enrich(ddb, runsTable, out);
    return out;
  }

  private static Map<String, Object> project(Map<String, AttributeValue> item) {
    var o = new LinkedHashMap<String, Object>();
    // needId from the SK (NEED#<id>) rather than a duplicated attribute.
    o.put("needId", item.get("SK").s().substring("NEED#".length()));
    for (String k : SAFE) {
      var v = item.get(k);
      if (v != null && v.s() != null) o.put(k, v.s());
    }
    numeric(o, "requested", item);
    numeric(o, "received", item);
    numeric(o, "version", item);
    return o;
  }

  private static void numeric(Map<String, Object> o, String k, Map<String, AttributeValue> item) {
    var v = item.get(k);
    if (v != null && v.n() != null) o.put(k, Integer.parseInt(v.n()));
  }
}
