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
 *
 * <p>Object-level authorization: a non-privileged caller (volunteer) may read only their OWN run;
 * a run owned by another volunteer reads as not-found. LEAD/ADMIN (privileged) may read any run in
 * their org — these are the roles that coordinate and reassign runs.
 */
public class RunQueryService {
  private final DynamoDbClient ddb;
  private final String table;

  public RunQueryService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  /**
   * @param callerSub   the caller's Cognito sub (volunteer identity)
   * @param privileged  true when the caller is LEAD/ADMIN (may read any in-org run)
   * @return safe run projection, or {@code null} if absent, owned by another org, or — for a
   *         non-privileged caller — owned by another volunteer.
   */
  public Map<String, Object> get(String runId, String callerOrgId, String callerSub, boolean privileged) {
    var item = ddb.getItem(GetItemRequest.builder().tableName(table).key(RunsKeys.run(runId)).build()).item();
    if (item == null || item.isEmpty()) return null;
    var orgId = item.get("orgId");
    if (orgId == null || !callerOrgId.equals(orgId.s())) return null;
    var vol = item.get("volunteerId");
    if (!privileged && (vol == null || !callerSub.equals(vol.s()))) return null;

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
    RunEnricher.enrich(ddb, table, java.util.List.of(out));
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
