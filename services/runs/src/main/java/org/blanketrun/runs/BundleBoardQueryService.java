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
 * Volunteer available-bundles board. Reads the sparse GSI3 index on RunsTable ALLOC# items, which
 * carries keys only while a bundle is AVAILABLE (the claim transaction removes them, expire/release
 * restore them) — so the query returns exactly the currently claimable bundles for the org, with no
 * filter pass and perfect consistency with the claim path. Org-scoped by the partition key.
 *
 * <p>MVP scopes by org only (single city). City partitioning (GSI3PK = AVAIL#org#city) is a later
 * refinement and needs cityId threaded onto BundleEventPayload.
 */
public class BundleBoardQueryService {
  private final DynamoDbClient ddb;
  private final String table;

  public BundleBoardQueryService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public List<Map<String, Object>> listAvailable(String orgId) {
    var res = ddb.query(QueryRequest.builder().tableName(table)
        .indexName("GSI3")
        .keyConditionExpression("GSI3PK = :pk")
        .expressionAttributeValues(Map.of(":pk", s("AVAIL#" + orgId)))
        .build());
    var out = new ArrayList<Map<String, Object>>();
    for (var item : res.items()) {
      var o = new LinkedHashMap<String, Object>();
      o.put("bundleId", item.get("PK").s().substring("ALLOC#".length()));
      str(o, "pointId", item);
      str(o, "code", item);
      str(o, "itemsSummary", item);
      str(o, "itemTypes", item);
      num(o, "qtyTotal", item);
      out.add(o);
    }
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
