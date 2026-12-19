package org.blanketrun.runs;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Read model for a single run (volunteer/lead run tracking). Returns only client-safe fields — never
 * the pickup-code hash, the outbox columns (lastEvent/lastEventData) or the GSI projection keys — and
 * scopes by orgId so a cross-tenant id reads as not-found (hides existence rather than 403).
 */
public class RunQueryService {
  private final DynamoDbClient ddb;
  private final String table;

  public RunQueryService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  /** @return safe run projection, or {@code null} if absent or owned by another org. */
  public Map<String, Object> get(String runId, String callerOrgId) {
    var item = ddb.getItem(GetItemRequest.builder().tableName(table).key(RunsKeys.run(runId)).build()).item();
    if (item == null || item.isEmpty()) return null;
    var orgId = item.get("orgId");
    if (orgId == null || !callerOrgId.equals(orgId.s())) return null;

    var out = new LinkedHashMap<String, Object>();
    out.put("runId", runId);
    str(out, "state", item);
    str(out, "bundleId", item);
    str(out, "needId", item);
    str(out, "volunteerId", item);
    num(out, "qty", item);
    str(out, "leaseExpiresAt", item);
    str(out, "createdAt", item);
    str(out, "updatedAt", item);
    num(out, "version", item);
    return out;
  }

  private static void str(Map<String, Object> out, String k, Map<String, AttributeValue> item) {
    var v = item.get(k);
    if (v != null && v.s() != null) out.put(k, v.s());
  }

  private static void num(Map<String, Object> out, String k, Map<String, AttributeValue> item) {
    var v = item.get(k);
    if (v != null && v.n() != null) out.put(k, Integer.parseInt(v.n()));
  }
}
