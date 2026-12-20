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
          line.itemType(), line.requested(), 0, 1);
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
    int newVer = cmd.expectedVersion() + 1;
    var pre = new NeedEventPayload(NeedEventPayload.CHANGED, cmd.needId(), cmd.shelterId(),
        null, null, cmd.requested(), 0, newVer);
    var updated = applyVersioned(cmd.shelterId(), cmd.needId(), cmd.expectedVersion(),
        "SET requested = :r, updatedAt = :t, version = version + :one, lastEvent = :le, lastEventData = :led",
        Map.of(":r", n(cmd.requested()), ":t", s(Instant.now().toString()), ":one", n(1),
            ":le", s(NeedEventPayload.CHANGED), ":led", s(EventJson.data(pre))), Map.of());
    return List.of(new NeedEventPayload(NeedEventPayload.CHANGED, cmd.needId(),
        cmd.shelterId(), updated.get("orgId").s(), updated.get("itemType").s(), cmd.requested(), 0,
        Integer.parseInt(updated.get("version").n())));
  }

  public List<NeedEventPayload> cancelNeed(String shelterId, String needId, int expectedVersion) {
    int newVer = expectedVersion + 1;
    var pre = new NeedEventPayload(NeedEventPayload.CANCELLED, needId, shelterId, null, null, 0, 0, newVer);
    var updated = applyVersioned(shelterId, needId, expectedVersion,
        "SET #s = :c, updatedAt = :t, version = version + :one, lastEvent = :le, lastEventData = :led "
            + "REMOVE GSI1PK, GSI1SK",  // drop it off the open-needs board
        Map.of(":c", s("CANCELLED"), ":t", s(Instant.now().toString()), ":one", n(1),
            ":le", s(NeedEventPayload.CANCELLED), ":led", s(EventJson.data(pre))),
        Map.of("#s", "status"));
    return List.of(new NeedEventPayload(NeedEventPayload.CANCELLED, needId,
        shelterId, updated.get("orgId").s(), updated.get("itemType").s(), 0, 0,
        Integer.parseInt(updated.get("version").n())));
  }

  // Receipts are additive and concurrent (several volunteers may deliver to one need), so this is
  // NOT optimistic-locked on a guessed version. Transactional-outbox emission for receipts is
  // deferred: it needs per-EVENT idempotency (a unique receipt eventId the projector dedupes on),
  // not the monotonic item-version guard used by the other projections. Tracked in BUILD_LOG.
  public List<NeedEventPayload> confirmReceipt(String shelterId, String needId, int qty) {
    var res = ddb.updateItem(UpdateItemRequest.builder().tableName(table)
        .key(NeedsKeys.need(shelterId, needId))
        .updateExpression("SET received = received + :q, updatedAt = :t, version = version + :one")
        .conditionExpression("attribute_exists(PK)")
        .expressionAttributeValues(Map.of(":q", n(qty), ":t", s(Instant.now().toString()), ":one", n(1)))
        .returnValues(ReturnValue.ALL_NEW).build()).attributes();

    int received = Integer.parseInt(res.get("received").n());
    int requested = Integer.parseInt(res.get("requested").n());
    String status = res.get("status") != null ? res.get("status").s() : "OPEN";
    int version = Integer.parseInt(res.get("version").n());

    // When cumulative receipts meet or exceed the request, the need is fulfilled: flip it to
    // FULFILLED and drop it off the org-wide open-needs board (GSI1), exactly as a cancel does, so a
    // met need stops showing to leads/volunteers. A still-partial receipt leaves it OPEN and on the
    // board - the remaining = requested - received is then shown in the UI. The flip is guarded on
    // status = OPEN so two concurrent receipts that both cross the threshold only fulfill once.
    if (received >= requested && "OPEN".equals(status)) {
      try {
        var done = ddb.updateItem(UpdateItemRequest.builder().tableName(table)
            .key(NeedsKeys.need(shelterId, needId))
            .updateExpression("SET #s = :f, updatedAt = :t, version = version + :one REMOVE GSI1PK, GSI1SK")
            .conditionExpression("#s = :open")
            .expressionAttributeNames(Map.of("#s", "status"))
            .expressionAttributeValues(Map.of(":f", s("FULFILLED"), ":open", s("OPEN"),
                ":t", s(Instant.now().toString()), ":one", n(1)))
            .returnValues(ReturnValue.ALL_NEW).build()).attributes();
        version = Integer.parseInt(done.get("version").n());
      } catch (ConditionalCheckFailedException alreadyFulfilled) {
        // A concurrent receipt fulfilled it first; the need is already off the board. Not an error.
      }
    }

    return List.of(new NeedEventPayload(NeedEventPayload.RECEIVED, needId,
        shelterId, res.get("orgId").s(), res.get("itemType").s(), 0, qty, version));
  }

  /** Optimistic-locked update; 409 STALE_NEED on version mismatch. Returns the new item image. */
  private Map<String, AttributeValue> applyVersioned(String shelterId, String needId, int expectedVersion,
      String setExpr, Map<String, AttributeValue> values, Map<String, String> names) {
    var vals = new HashMap<>(values);
    vals.put(":v", n(expectedVersion));
    try {
      return ddb.updateItem(UpdateItemRequest.builder().tableName(table)
          .key(NeedsKeys.need(shelterId, needId))
          .updateExpression(setExpr)
          .conditionExpression("version = :v")
          .expressionAttributeValues(vals)
          .expressionAttributeNames(names.isEmpty() ? null : names)
          .returnValues(ReturnValue.ALL_NEW).build()).attributes();
    } catch (ConditionalCheckFailedException e) {
      throw new ApiError(409, "STALE_NEED", "Need was modified; reload and retry");
    }
  }
}
