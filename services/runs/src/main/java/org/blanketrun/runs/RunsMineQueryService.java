package org.blanketrun.runs;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.blanketrun.common.Av.s;

/**
 * A volunteer's own runs, newest first. Reads GSI1 (GSI1PK = VOL#&lt;volunteerId&gt;), which every RUN#
 * item carries from the claim write. The item's authoritative {@code state} attribute is returned
 * (GSI1SK keeps its CLAIMED#... creation prefix across transitions, so we never trust it for state).
 * Returns only client-safe fields - never the pickup-code hash or the outbox columns.
 */
public class RunsMineQueryService {
  private final DynamoDbClient ddb;
  private final String table;

  public RunsMineQueryService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public List<Map<String, Object>> listMine(String volunteerId) {
    var res = ddb.query(QueryRequest.builder().tableName(table)
        .indexName("GSI1")
        .keyConditionExpression("GSI1PK = :pk")
        .expressionAttributeValues(Map.of(":pk", s("VOL#" + volunteerId)))
        .scanIndexForward(false)   // newest first
        .build());
    var out = new ArrayList<Map<String, Object>>();
    for (var item : res.items()) {
      var pk = item.get("PK");
      if (pk == null || !pk.s().startsWith("RUN#")) continue;   // skip the VOL# meta row
      var o = new LinkedHashMap<String, Object>();
      o.put("runId", pk.s().substring("RUN#".length()));
      str(o, "state", item);
      str(o, "bundleId", item);
      str(o, "needId", item);
      num(o, "qty", item);
      str(o, "leaseExpiresAt", item);
      str(o, "createdAt", item);
      str(o, "updatedAt", item);
      num(o, "version", item);
      out.add(o);
    }
    RunEnricher.enrich(ddb, table, out);
    return out;
  }

  private static void str(Map<String, Object> o, String k, Map<String, AttributeValue> item) {
    var v = item.get(k);
    if (v != null && v.s() != null) o.put(k, v.s());
  }

  private static void num(Map<String, Object> o, String k, Map<String, AttributeValue> item) {
    var v = item.get(k);
    if (v != null && v.n() != null) o.put(k, Integer.parseInt(v.n()));
  }
}
