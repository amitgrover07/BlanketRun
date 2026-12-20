package org.blanketrun.needs;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.EventJson;
import org.blanketrun.common.NeedEventPayload;
import org.blanketrun.common.Ulid;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;
import static org.blanketrun.common.Av.*;

public class NeedsService {
  private final DynamoDbClient ddb;
  private final String table;

  /** TONIGHT needs are due by IST midnight, so they may only be posted before this IST hour. */
  static final ZoneId IST = ZoneId.of("Asia/Kolkata");
  static final int TONIGHT_CUTOFF_HOUR = 16; // 4 PM IST

  public NeedsService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  /** Whether a TONIGHT need may be posted at the given IST time (only before the 4 PM cutoff). */
  static boolean tonightAllowed(ZonedDateTime nowIst) {
    return nowIst.getHour() < TONIGHT_CUTOFF_HOUR;
  }

  /** Priority rank so GSI1SK sorts ascending into urgency order (TONIGHT first), then by time. */
  static String urgencyRank(String urgency) {
    return switch (urgency) { case "TONIGHT" -> "1"; case "48H" -> "2"; default -> "3"; };
  }
  /** Open-needs index partition for an org+city (GSI1 was designed for this; see needs-service.ts). */
  static String openGsiPk(String orgId, String cityId) { return orgId + "#" + cityId + "#OPEN"; }

  /** orgId of the shelter from the local registry copy, or null if unknown (for the IDOR guard). */
  public String shelterOrg(String shelterId) {
    var item = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(NeedsKeys.shelter(shelterId)).consistentRead(true).build()).item();
    return (item == null || item.isEmpty() || item.get("orgId") == null) ? null : item.get("orgId").s();
  }

  /** Project a ShelterRegistered event into the local shelter copy (idempotent upsert). */
  public void applyShelterRegistered(String shelterId, String orgId, String type, String name) {
    ddb.putItem(PutItemRequest.builder().tableName(table).item(Map.ofEntries(
        Map.entry("PK", s("SHELTER#" + shelterId)), Map.entry("SK", s("META")),
        Map.entry("orgId", s(orgId)), Map.entry("type", s(type)), Map.entry("name", s(name)))).build());
  }

  public List<NeedEventPayload> postNeeds(PostNeedsCommand cmd) {
    String requestId = "req_" + Ulid.next();
    String now = Instant.now().toString();
    var events = new ArrayList<NeedEventPayload>();
    for (NeedLine line : cmd.lines()) {
      String needId = "need_" + Ulid.next();
      var payload = new NeedEventPayload(NeedEventPayload.POSTED, needId, cmd.shelterId(), cmd.orgId(),
          line.itemType(), line.requested(), 0, 1, 0, "OPEN");
      // Transactional outbox: the event fields ride on the same write that changes state (architecture §4).
      ddb.putItem(PutItemRequest.builder().tableName(table).item(Map.ofEntries(
          Map.entry("PK", s("SHELTER#" + cmd.shelterId())), Map.entry("SK", s("NEED#" + needId)),
          Map.entry("requestId", s(requestId)),
          Map.entry("orgId", s(cmd.orgId())), Map.entry("cityId", s(cmd.cityId())),
          Map.entry("shelterId", s(cmd.shelterId())),
          Map.entry("itemType", s(line.itemType())), Map.entry("size", s(line.size())),
          Map.entry("requested", n(line.requested())), Map.entry("received", n(0)),
          Map.entry("urgency", s(line.urgency())), Map.entry("status", s("OPEN")),
          Map.entry("version", n(1)), Map.entry("createdAt", s(now)), Map.entry("updatedAt", s(now)),
          Map.entry("source", s("FORM")),
          // GSI1: org/city open-needs board, sorted by urgency rank then time (oldest first).
          Map.entry("GSI1PK", s(openGsiPk(cmd.orgId(), cmd.cityId()))),
          Map.entry("GSI1SK", s(urgencyRank(line.urgency()) + "#" + now + "#" + needId)),
          Map.entry("lastEvent", s(NeedEventPayload.POSTED)),
          Map.entry("lastEventData", s(EventJson.data(payload))))).build());
      events.add(payload);
    }
    return events;
  }

  public List<NeedEventPayload> updateNeed(UpdateNeedCommand cmd) {
    var cur = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(NeedsKeys.need(cmd.shelterId(), cmd.needId())).consistentRead(true).build()).item();
    if (cur == null || cur.isEmpty()) throw new ApiError(409, "STALE_NEED", "Need was modified; reload and retry");
    String status = cur.get("status") != null ? cur.get("status").s() : "OPEN";
    if ("CANCELLED".equals(status))
      throw new ApiError(409, "NEED_CANCELLED", "Cancelled need cannot be modified");
    String orgId = cur.get("orgId") != null ? cur.get("orgId").s() : null;
    String cityId = cur.get("cityId") != null ? cur.get("cityId").s() : null;
    String itemType = cur.get("itemType") != null ? cur.get("itemType").s() : null;
    String urgency = cur.get("urgency") != null ? cur.get("urgency").s() : "WEEK";
    String createdAt = cur.get("createdAt") != null ? cur.get("createdAt").s() : Instant.now().toString();
    int received = cur.get("received") != null ? Integer.parseInt(cur.get("received").n()) : 0;

    int newVer = cmd.expectedVersion() + 1;
    String newStatus = cmd.requested() <= received ? "FULFILLED" : "OPEN";
    var pre = new NeedEventPayload(NeedEventPayload.CHANGED, cmd.needId(), cmd.shelterId(),
        orgId, itemType, cmd.requested(), 0, newVer, received, newStatus);
    var vals = new HashMap<String, AttributeValue>(Map.of(
        ":r", n(cmd.requested()), ":ns", s(newStatus), ":cancelled", s("CANCELLED"),
        ":t", s(Instant.now().toString()), ":one", n(1),
        ":le", s(NeedEventPayload.CHANGED), ":led", s(EventJson.data(pre))));
    String expr;
    if ("FULFILLED".equals(newStatus)) {
      expr = "SET requested = :r, #s = :ns, updatedAt = :t, version = version + :one, lastEvent = :le, lastEventData = :led "
          + "REMOVE GSI1PK, GSI1SK";
    } else if (orgId != null && cityId != null) {
      vals.put(":gpk", s(openGsiPk(orgId, cityId)));
      vals.put(":gsk", s(urgencyRank(urgency) + "#" + createdAt + "#" + cmd.needId()));
      expr = "SET requested = :r, #s = :ns, GSI1PK = :gpk, GSI1SK = :gsk, updatedAt = :t, "
          + "version = version + :one, lastEvent = :le, lastEventData = :led";
    } else {
      expr = "SET requested = :r, #s = :ns, updatedAt = :t, version = version + :one, lastEvent = :le, lastEventData = :led";
    }
    var updated = applyVersioned(cmd.shelterId(), cmd.needId(), cmd.expectedVersion(),
        expr, "version = :v AND #s <> :cancelled", vals, Map.of("#s", "status"));
    return List.of(new NeedEventPayload(NeedEventPayload.CHANGED, cmd.needId(),
        cmd.shelterId(), updated.get("orgId").s(), updated.get("itemType").s(), cmd.requested(), 0,
        Integer.parseInt(updated.get("version").n()), received, newStatus));
  }

  public List<NeedEventPayload> cancelNeed(String shelterId, String needId, int expectedVersion) {
    var cur = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(NeedsKeys.need(shelterId, needId)).consistentRead(true).build()).item();
    if (cur == null || cur.isEmpty()) throw new ApiError(409, "STALE_NEED", "Need was modified; reload and retry");
    String orgId = cur.get("orgId") != null ? cur.get("orgId").s() : null;
    String itemType = cur.get("itemType") != null ? cur.get("itemType").s() : null;
    int newVer = expectedVersion + 1;
    var pre = new NeedEventPayload(NeedEventPayload.CANCELLED, needId, shelterId, orgId, itemType, 0, 0, newVer, null, "CANCELLED");
    var updated = applyVersioned(shelterId, needId, expectedVersion,
        "SET #s = :c, updatedAt = :t, version = version + :one, lastEvent = :le, lastEventData = :led "
            + "REMOVE GSI1PK, GSI1SK",  // drop it off the open-needs board
        "version = :v",
        Map.of(":c", s("CANCELLED"), ":t", s(Instant.now().toString()), ":one", n(1),
            ":le", s(NeedEventPayload.CANCELLED), ":led", s(EventJson.data(pre))),
        Map.of("#s", "status"));
    return List.of(new NeedEventPayload(NeedEventPayload.CANCELLED, needId,
        shelterId, updated.get("orgId").s(), updated.get("itemType").s(), 0, 0,
        Integer.parseInt(updated.get("version").n()), null, "CANCELLED"));
  }

  // Receipts are additive and concurrent (several volunteers or walk-ins may deliver to one need).
  // Optimistic CAS on `version` lets us emit the NeedReceived transactional outbox (with cumulative
  // receivedTotal and resulting status) atomically on the same UpdateItem so EventBridge ->
  // RunsProjector keeps PLEDGE# in sync even under out-of-order or concurrent deliveries.
  public List<NeedEventPayload> confirmReceipt(String shelterId, String needId, int qty) {
    for (int attempt = 0; attempt < 6; attempt++) {
      var cur = ddb.getItem(GetItemRequest.builder().tableName(table)
          .key(NeedsKeys.need(shelterId, needId)).consistentRead(true).build()).item();
      if (cur == null || cur.isEmpty())
        throw new ApiError(404, "UNKNOWN_NEED", "No such need for this shelter");
      String status = cur.get("status") != null ? cur.get("status").s() : "OPEN";
      if ("CANCELLED".equals(status))
        throw new ApiError(409, "NEED_CANCELLED", "Cannot record receipt on a cancelled need");

      int oldRecv = cur.get("received") != null ? Integer.parseInt(cur.get("received").n()) : 0;
      int requested = Integer.parseInt(cur.get("requested").n());
      int oldVer = cur.get("version") != null ? Integer.parseInt(cur.get("version").n()) : 1;
      String orgId = cur.get("orgId").s();
      String itemType = cur.get("itemType").s();

      int newRecv = oldRecv + qty;
      int newVer = oldVer + 1;
      String newStatus = newRecv >= requested ? "FULFILLED" : status;
      var payload = new NeedEventPayload(NeedEventPayload.RECEIVED, needId, shelterId, orgId,
          itemType, requested, qty, newVer, newRecv, newStatus);
      String expr = "SET received = :nr, #s = :ns, updatedAt = :t, version = :nv, lastEvent = :le, lastEventData = :led"
          + ("FULFILLED".equals(newStatus) ? " REMOVE GSI1PK, GSI1SK" : "");
      try {
        ddb.updateItem(UpdateItemRequest.builder().tableName(table)
            .key(NeedsKeys.need(shelterId, needId))
            .updateExpression(expr)
            .conditionExpression("version = :ov AND #s <> :cancelled")
            .expressionAttributeNames(Map.of("#s", "status"))
            .expressionAttributeValues(Map.ofEntries(
                Map.entry(":nr", n(newRecv)), Map.entry(":ns", s(newStatus)),
                Map.entry(":t", s(Instant.now().toString())), Map.entry(":nv", n(newVer)),
                Map.entry(":ov", n(oldVer)), Map.entry(":cancelled", s("CANCELLED")),
                Map.entry(":le", s(NeedEventPayload.RECEIVED)),
                Map.entry(":led", s(EventJson.data(payload)))))
            .build());
        return List.of(payload);
      } catch (ConditionalCheckFailedException race) {
        // Concurrent update changed version/status -> retry with fresh read
      }
    }
    throw new ApiError(409, "STALE_NEED", "Need was modified concurrently; reload and retry");
  }

  /** Optimistic-locked update; 409 STALE_NEED on version mismatch. Returns the new item image. */
  private Map<String, AttributeValue> applyVersioned(String shelterId, String needId, int expectedVersion,
      String setExpr, String condExpr, Map<String, AttributeValue> values, Map<String, String> names) {
    var vals = new HashMap<>(values);
    vals.put(":v", n(expectedVersion));
    try {
      return ddb.updateItem(UpdateItemRequest.builder().tableName(table)
          .key(NeedsKeys.need(shelterId, needId))
          .updateExpression(setExpr)
          .conditionExpression(condExpr)
          .expressionAttributeValues(vals)
          .expressionAttributeNames(names.isEmpty() ? null : names)
          .returnValues(ReturnValue.ALL_NEW).build()).attributes();
    } catch (ConditionalCheckFailedException e) {
      throw new ApiError(409, "STALE_NEED", "Need was modified; reload and retry");
    }
  }
}
