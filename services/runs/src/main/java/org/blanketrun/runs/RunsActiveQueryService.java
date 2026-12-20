package org.blanketrun.runs;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ScanRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.blanketrun.common.Av.s;

/**
 * Active runs for a lead/admin to act on (confirm pickup, redirect): RUN# items in the caller's org
 * whose state is CLAIMED / PICKED_UP / REDIRECTED. Returns only client-safe fields.
 *
 * <p>MVP: this scans RunsTable with a filter. It is bounded (one org's in-flight runs are few) and is
 * only reachable by LEAD/ADMIN. The production refinement is a dedicated org+state GSI
 * (GSI = ACTIVE#&lt;orgId&gt; -&gt; state#createdAt); swap the scan for a query when that index lands.
 */
public class RunsActiveQueryService {
  private final DynamoDbClient ddb;
  private final String table;

  public RunsActiveQueryService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public List<Map<String, Object>> listActive(String orgId) {
    var res = ddb.scan(ScanRequest.builder().tableName(table)
        .filterExpression("begins_with(PK, :r) AND orgId = :o AND #st IN (:c, :p, :d)")
        .expressionAttributeNames(Map.of("#st", "state"))
        .expressionAttributeValues(Map.of(
            ":r", s("RUN#"), ":o", s(orgId),
            ":c", s("CLAIMED"), ":p", s("PICKED_UP"), ":d", s("REDIRECTED")))
        .build());
    var out = new ArrayList<Map<String, Object>>();
    for (var item : res.items()) {
      var o = new LinkedHashMap<String, Object>();
      o.put("runId", item.get("PK").s().substring("RUN#".length()));
      str(o, "state", item);
      str(o, "bundleId", item);
      str(o, "needId", item);
      str(o, "volunteerId", item);
      num(o, "qty", item);
      str(o, "leaseExpiresAt", item);
      str(o, "createdAt", item);
      out.add(o);
    }
    out.sort((a, b) -> String.valueOf(b.get("createdAt")).compareTo(String.valueOf(a.get("createdAt"))));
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
