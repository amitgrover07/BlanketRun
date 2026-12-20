package org.blanketrun.needs;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.util.*;

import static org.blanketrun.common.Av.s;

/**
 * Joins PLEDGE# projections from RunsTable onto Needs read-model rows so volunteers, leads, and
 * shelters can see live claimed-in-transit counts ({@code pledged}), true unclaimed capacity
 * ({@code unclaimed}), and {@code pledgeStatus} without changing the source-of-truth split.
 */
final class NeedPledgeEnricher {
  private NeedPledgeEnricher() {}

  static void enrich(DynamoDbClient ddb, String runsTable, List<Map<String, Object>> needs) {
    if (needs == null || needs.isEmpty()) return;

    Map<String, Map<String, AttributeValue>> fetched = Collections.emptyMap();
    if (runsTable != null && !runsTable.isBlank()) {
      var keys = new ArrayList<Map<String, AttributeValue>>();
      var seen = new HashSet<String>();
      for (var n : needs) {
        Object id = n.get("needId");
        if (id instanceof String nid && !nid.isBlank() && seen.add(nid)) {
          keys.add(Map.of("PK", s("PLEDGE#" + nid), "SK", s("META")));
        }
      }
      if (!keys.isEmpty()) {
        fetched = batchGet(ddb, runsTable, keys);
      }
    }

    for (var n : needs) {
      String nid = String.valueOf(n.get("needId"));
      int requested = intVal(n.get("requested"));
      int received = intVal(n.get("received"));
      var p = fetched.get("PLEDGE#" + nid);
      if (p != null) {
        int pledged = p.get("pledged") != null ? Integer.parseInt(p.get("pledged").n()) : 0;
        int remaining = p.get("remaining") != null
            ? Integer.parseInt(p.get("remaining").n())
            : Math.max(0, requested - pledged - received);
        n.put("pledged", pledged);
        n.put("unclaimed", remaining);
        if (p.get("status") != null && p.get("status").s() != null) {
          n.put("pledgeStatus", p.get("status").s());
        }
      } else {
        n.put("pledged", 0);
        n.put("unclaimed", Math.max(0, requested - received));
      }
    }
  }

  private static Map<String, Map<String, AttributeValue>> batchGet(
      DynamoDbClient ddb, String table, List<Map<String, AttributeValue>> keys) {
    var out = new HashMap<String, Map<String, AttributeValue>>();
    for (int i = 0; i < keys.size(); i += 100) {
      var batch = keys.subList(i, Math.min(i + 100, keys.size()));
      Map<String, KeysAndAttributes> pending = Map.of(
          table, KeysAndAttributes.builder().keys(batch).build());
      for (int attempt = 0; attempt < 3 && pending != null && !pending.isEmpty(); attempt++) {
        var res = ddb.batchGetItem(BatchGetItemRequest.builder().requestItems(pending).build());
        var items = res.responses().get(table);
        if (items != null) {
          for (var item : items) {
            var pk = item.get("PK");
            if (pk != null && pk.s() != null) out.put(pk.s(), item);
          }
        }
        pending = res.hasUnprocessedKeys() && !res.unprocessedKeys().isEmpty()
            ? res.unprocessedKeys() : null;
      }
    }
    return out;
  }

  private static int intVal(Object o) {
    return (o instanceof Number num) ? num.intValue() : 0;
  }
}
