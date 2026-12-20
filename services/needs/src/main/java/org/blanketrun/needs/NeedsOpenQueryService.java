package org.blanketrun.needs;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.blanketrun.common.Av.s;

/**
 * Org/city-wide OPEN needs board (volunteer + lead view). Reads GSI1, whose sort key is
 * {@code <urgencyRank>#<createdAt>#<needId>} — so DynamoDB returns rows already ordered by urgency
 * (TONIGHT → 48H → WEEK) and then oldest-first within an urgency. No shelterId needed; org scope is
 * taken from the caller's JWT. Returns only client-safe fields.
 */
public class NeedsOpenQueryService {
  private static final List<String> SAFE = List.of(
      "itemType", "size", "urgency", "status", "shelterId", "createdAt", "updatedAt");

  private final DynamoDbClient ddb;
  private final String table;
  private final String runsTable;

  public NeedsOpenQueryService(DynamoDbClient ddb, String table) { this(ddb, table, null); }

  public NeedsOpenQueryService(DynamoDbClient ddb, String table, String runsTable) {
    this.ddb = ddb; this.table = table; this.runsTable = runsTable;
  }

  public List<Map<String, Object>> listOpen(String orgId, String cityId) {
    var res = ddb.query(QueryRequest.builder().tableName(table)
        .indexName("GSI1")
        .keyConditionExpression("GSI1PK = :pk")
        .expressionAttributeValues(Map.of(":pk", s(NeedsService.openGsiPk(orgId, cityId))))
        .build());
    var out = new ArrayList<Map<String, Object>>();
    for (var item : res.items()) out.add(project(item));
    NeedPledgeEnricher.enrich(ddb, runsTable, out);
    out.removeIf(n -> {
      Object ps = n.get("pledgeStatus");
      return "FULFILLED".equals(ps) || "CANCELLED".equals(ps);
    });
    return out;
  }

  private static Map<String, Object> project(Map<String, AttributeValue> item) {
    var o = new LinkedHashMap<String, Object>();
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
