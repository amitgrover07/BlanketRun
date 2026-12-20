package org.blanketrun.runs;
import org.blanketrun.common.BundleEventPayload;
import org.blanketrun.common.NeedEventPayload;
import org.blanketrun.common.UserEventPayload;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.HashMap;
import java.util.Map;
import static org.blanketrun.common.Av.*;

/**
 * Maintains PLEDGE# projections in RunsTable from Needs domain events.
 * In production these arrive via DynamoDB Streams -> EventBridge -> Lambda (at-least-once, ordered per item).
 * Each PLEDGE stores `needVersion`; non-create updates apply only when the event's version is newer,
 * so redelivered or out-of-order events are idempotent no-ops (architecture §8).
 */
public class RunsProjector {
  private final DynamoDbClient ddb;
  private final String table;
  public RunsProjector(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public void apply(NeedEventPayload e) {
    switch (e.type()) {
      case NeedEventPayload.POSTED -> posted(e);
      case NeedEventPayload.CHANGED -> changed(e);
      case NeedEventPayload.RECEIVED -> received(e);
      case NeedEventPayload.CANCELLED -> cancelled(e);
      default -> { /* unknown event types ignored */ }
    }
  }

  // ---- User events -> VOL# projection ----

  public void apply(UserEventPayload e) {
    if (UserEventPayload.APPROVED.equals(e.type())) userApproved(e);
  }

  private void userApproved(UserEventPayload e) {
    try {
      ddb.putItem(PutItemRequest.builder().tableName(table).item(Map.ofEntries(
          Map.entry("PK", s("VOL#" + e.userId())), Map.entry("SK", s("META")),
          Map.entry("activeClaims", n(0)), Map.entry("maxClaims", n(e.maxClaims())),
          Map.entry("orgId", s(e.orgId())), Map.entry("reliabilityScore", n(100)),
          Map.entry("version", n(1)), Map.entry("userVersion", n(e.version()))))
          .conditionExpression("attribute_not_exists(PK)").build());
    } catch (ConditionalCheckFailedException idempotent) { /* already projected; don't reset activeClaims */ }
  }

  // ---- Bundle events -> ALLOC# projection ----

  public void apply(BundleEventPayload e) {
    switch (e.type()) {
      case BundleEventPayload.CREATED -> bundleCreated(e);
      case BundleEventPayload.VOIDED -> bundleGuarded(e, "SET #s = :void, bundleVersion = :v REMOVE GSI3PK, GSI3SK",
          Map.of(":void", s("VOID")), Map.of("#s", "status"));
      case BundleEventPayload.ADJUSTED -> bundleGuarded(e, "SET qtyTotal = :q, bundleVersion = :v",
          Map.of(":q", n(e.qtyTotal())), Map.of());
      default -> { /* ignored */ }
    }
  }

  private void bundleCreated(BundleEventPayload e) {
    var item = new HashMap<String, AttributeValue>(Map.ofEntries(
        Map.entry("PK", s("ALLOC#" + e.bundleId())), Map.entry("SK", s("META")),
        Map.entry("status", s("AVAILABLE")), Map.entry("orgId", s(e.orgId())),
        Map.entry("pointId", s(e.pointId())), Map.entry("qtyTotal", n(e.qtyTotal())),
        // Sparse GSI3 = available-bundles board (per org). Present only while AVAILABLE; the claim
        // transaction REMOVEs these keys and expire/release re-adds them.
        Map.entry("GSI3PK", s("AVAIL#" + e.orgId())), Map.entry("GSI3SK", s(e.bundleId())),
        Map.entry("version", n(1)), Map.entry("bundleVersion", n(e.version()))));
    if (e.code() != null && !e.code().isBlank()) item.put("code", s(e.code()));
    if (e.itemsSummary() != null && !e.itemsSummary().isBlank()) item.put("itemsSummary", s(e.itemsSummary()));
    if (e.itemTypes() != null && !e.itemTypes().isBlank()) item.put("itemTypes", s(e.itemTypes()));
    try {
      ddb.putItem(PutItemRequest.builder().tableName(table).item(item)
          .conditionExpression("attribute_not_exists(PK)").build());
    } catch (ConditionalCheckFailedException idempotent) { /* already projected */ }
  }

  /** Apply a bundle mutation only when the ALLOC is still AVAILABLE and the event is newer. */
  private void bundleGuarded(BundleEventPayload e, String setExpr,
      Map<String, AttributeValue> values, Map<String, String> names) {
    var vals = new HashMap<>(values);
    vals.put(":v", n(e.version()));
    vals.put(":avail", s("AVAILABLE"));
    var allNames = new HashMap<>(names);
    allNames.put("#st", "status");
    try {
      ddb.updateItem(UpdateItemRequest.builder().tableName(table)
          .key(RunsKeys.alloc(e.bundleId()))
          .updateExpression(setExpr)
          .conditionExpression("attribute_exists(PK) AND #st = :avail AND bundleVersion < :v")
          .expressionAttributeValues(vals)
          .expressionAttributeNames(allNames)
          .build());
    } catch (ConditionalCheckFailedException staleOrNotAvailable) { /* idempotent no-op */ }
  }

  private void posted(NeedEventPayload e) {
    try {
      ddb.putItem(PutItemRequest.builder().tableName(table).item(Map.ofEntries(
          Map.entry("PK", s("PLEDGE#" + e.needId())), Map.entry("SK", s("META")),
          Map.entry("shelterId", s(e.shelterId())), Map.entry("orgId", s(e.orgId())),
          Map.entry("itemType", s(e.itemType())),
          Map.entry("requested", n(e.requested())), Map.entry("pledged", n(0)),
          Map.entry("received", n(0)), Map.entry("remaining", n(e.requested())),
          Map.entry("status", s("OPEN")), Map.entry("version", n(1)),
          Map.entry("needVersion", n(e.version()))))
          .conditionExpression("attribute_not_exists(PK)").build());
    } catch (ConditionalCheckFailedException idempotent) { /* already projected */ }
  }

  private void changed(NeedEventPayload e) {
    var cur = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.pledge(e.needId())).consistentRead(true).build()).item();
    if (cur == null || cur.isEmpty()) return;
    int pledged = Integer.parseInt(cur.get("pledged").n());
    int received = Integer.parseInt(cur.get("received").n());
    String curStatus = cur.get("status") != null ? cur.get("status").s() : "OPEN";
    int remaining = Math.max(0, e.requested() - pledged - received);
    String newStatus = "CANCELLED".equals(curStatus)
        ? "CANCELLED"
        : (("FULFILLED".equals(e.status()) || e.requested() <= received) ? "FULFILLED" : "OPEN");
    guardedUpdate(e,
        "SET requested = :r, remaining = :rem, #s = :ns, needVersion = :v",
        Map.of(":r", n(e.requested()), ":rem", n(remaining), ":ns", s(newStatus)),
        Map.of("#s", "status"));
  }

  private void received(NeedEventPayload e) {
    // A receipt converts pledged (in-transit) items into received; only the unpledged (walk-in)
    // portion reduces the unmet `remaining`. Keeps remaining = max(0, requested - pledged - received)
    // exact. Uses cumulative `receivedTotal` when available (order-independent under EventBridge
    // reordering) and falls back to `receivedDelta` for legacy callers.
    for (int attempt = 0; attempt < 6; attempt++) {
      var cur = ddb.getItem(GetItemRequest.builder().tableName(table)
          .key(RunsKeys.pledge(e.needId())).consistentRead(true).build()).item();
      if (cur == null || cur.isEmpty()) return;
      int requested = cur.get("requested") != null ? Integer.parseInt(cur.get("requested").n()) : 0;
      int pledged = Integer.parseInt(cur.get("pledged").n());
      int received = Integer.parseInt(cur.get("received").n());
      int remaining = Integer.parseInt(cur.get("remaining").n());
      String curStatus = cur.get("status") != null ? cur.get("status").s() : "OPEN";
      var nvAttr = cur.get("needVersion");
      if (nvAttr != null && Integer.parseInt(nvAttr.n()) >= e.version()) return;  // already applied

      int d = e.receivedTotal() != null ? Math.max(0, e.receivedTotal() - received) : e.receivedDelta();
      int consumed = Math.min(d, pledged);
      int newPledged = pledged - consumed;
      int newReceived = received + d;
      int newRemaining = Math.max(0, requested - newPledged - newReceived);
      String newStatus = "CANCELLED".equals(curStatus)
          ? "CANCELLED"
          : (("FULFILLED".equals(e.status()) || newReceived >= requested) ? "FULFILLED" : curStatus);
      try {
        ddb.updateItem(UpdateItemRequest.builder().tableName(table).key(RunsKeys.pledge(e.needId()))
            .updateExpression("SET pledged = :p, received = :rc, remaining = :rem, #s = :ns, needVersion = :v")
            .conditionExpression("attribute_exists(PK) AND pledged = :op AND received = :orc AND remaining = :orem")
            .expressionAttributeNames(Map.of("#s", "status"))
            .expressionAttributeValues(Map.ofEntries(
                Map.entry(":p", n(newPledged)), Map.entry(":rc", n(newReceived)),
                Map.entry(":rem", n(newRemaining)), Map.entry(":ns", s(newStatus)),
                Map.entry(":v", n(e.version())),
                Map.entry(":op", n(pledged)), Map.entry(":orc", n(received)), Map.entry(":orem", n(remaining))))
            .build());
        return;  // applied
      } catch (ConditionalCheckFailedException cas) {
        // a concurrent write changed the pledge (or the event was already applied) -> re-read and retry
      }
    }
  }

  private void cancelled(NeedEventPayload e) {
    guardedUpdate(e,
        "SET #s = :c, needVersion = :v",
        Map.of(":c", s("CANCELLED")), Map.of("#s", "status"));
  }

  /** Apply only when the event version is newer than the stored needVersion; redelivery/reorder = no-op. */
  private void guardedUpdate(NeedEventPayload e, String setExpr,
      Map<String, AttributeValue> values, Map<String, String> names) {
    var vals = new HashMap<>(values);
    vals.put(":v", n(e.version()));
    try {
      ddb.updateItem(UpdateItemRequest.builder().tableName(table)
          .key(RunsKeys.pledge(e.needId()))
          .updateExpression(setExpr)
          .conditionExpression("attribute_exists(PK) AND needVersion < :v")
          .expressionAttributeValues(vals)
          .expressionAttributeNames(names.isEmpty() ? null : names)
          .build());
    } catch (ConditionalCheckFailedException staleOrMissing) { /* idempotent no-op */ }
  }
}
