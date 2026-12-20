package org.blanketrun.runs;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.util.*;

import static org.blanketrun.common.Av.s;

/**
 * Enriches run read-model items with safe fields from their PLEDGE# and ALLOC# projections in
 * RunsTable (need status/item/shelter/remaining and bundle point/code/items) so volunteers and
 * leads immediately see what they are carrying and whether a shelter's need changed mid-route.
 */
final class RunEnricher {
  private RunEnricher() {}

  static void enrich(DynamoDbClient ddb, String table, List<Map<String, Object>> runs) {
    if (runs == null || runs.isEmpty()) return;

    var keyMap = new LinkedHashMap<String, Map<String, AttributeValue>>();
    for (var r : runs) {
      Object nId = r.get("needId");
      if (nId instanceof String s && !s.isBlank()) {
        keyMap.putIfAbsent("PLEDGE#" + s, Map.of("PK", s("PLEDGE#" + s), "SK", s("META")));
      }
      Object bId = r.get("bundleId");
      if (bId instanceof String s && !s.isBlank()) {
        keyMap.putIfAbsent("ALLOC#" + s, Map.of("PK", s("ALLOC#" + s), "SK", s("META")));
      }
      Object vId = r.get("volunteerId");
      if (vId instanceof String s && !s.isBlank()) {
        keyMap.putIfAbsent("VOL#" + s, Map.of("PK", s("VOL#" + s), "SK", s("META")));
      }
    }
    if (keyMap.isEmpty()) return;

    var fetched = batchGet(ddb, table, new ArrayList<>(keyMap.values()));
    for (var r : runs) {
      Object nId = r.get("needId");
      if (nId instanceof String s && !s.isBlank()) {
        var p = fetched.get("PLEDGE#" + s);
        if (p != null) {
          putStr(r, "needStatus", p.get("status"));
          putStr(r, "needItemType", p.get("itemType"));
          putStr(r, "shelterId", p.get("shelterId"));
          putNum(r, "needRequested", p.get("requested"));
          putNum(r, "needRemaining", p.get("remaining"));
        }
      }
      Object bId = r.get("bundleId");
      if (bId instanceof String s && !s.isBlank()) {
        var a = fetched.get("ALLOC#" + s);
        if (a != null) {
          putStr(r, "pointId", a.get("pointId"));
          putStr(r, "bundleCode", a.get("code"));
          putStr(r, "itemsSummary", a.get("itemsSummary"));
          putStr(r, "itemTypes", a.get("itemTypes"));
        }
      }
      Object vId = r.get("volunteerId");
      if (vId instanceof String s && !s.isBlank()) {
        var v = fetched.get("VOL#" + s);
        if (v != null) {
          putStr(r, "volunteerEmail", v.get("email"));
        }
      }
    }
  }

  private static Map<String, Map<String, AttributeValue>> batchGet(
      DynamoDbClient ddb, String table, List<Map<String, AttributeValue>> keys) {
    var out = new HashMap<String, Map<String, AttributeValue>>();
    for (int i = 0; i < keys.size(); i += 100) {
      List<Map<String, AttributeValue>> batch = keys.subList(i, Math.min(i + 100, keys.size()));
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

  private static void putStr(Map<String, Object> o, String k, AttributeValue v) {
    if (v != null && v.s() != null) o.put(k, v.s());
  }

  private static void putNum(Map<String, Object> o, String k, AttributeValue v) {
    if (v != null && v.n() != null) o.put(k, Integer.parseInt(v.n()));
  }
}
