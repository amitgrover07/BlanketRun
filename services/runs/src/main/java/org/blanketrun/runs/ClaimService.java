package org.blanketrun.runs;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.EventJson;
import org.blanketrun.common.PickupCode;
import org.blanketrun.common.Ulid;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import static org.blanketrun.common.Av.*;

public class ClaimService {
  private final DynamoDbClient ddb;
  private final String table;
  private final int leaseMinutes;
  private final LeaseScheduler scheduler;

  public ClaimService(DynamoDbClient ddb, String table, int leaseMinutes, LeaseScheduler scheduler) {
    this.ddb = ddb; this.table = table; this.leaseMinutes = leaseMinutes; this.scheduler = scheduler;
  }

  public ClaimResult claim(ClaimCommand cmd) {
    var alloc = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.alloc(cmd.bundleId())).consistentRead(true).build()).item();
    if (alloc == null || alloc.isEmpty()) throw new ApiError(404, "BUNDLE_NOT_FOUND", "Bundle not found");
    // Tenant isolation: the caller's org (from the JWT in prod, never the body) must own the bundle.
    // orgId persisted on the RUN is the authoritative bundle org, not the client-supplied value.
    String bundleOrg = alloc.get("orgId").s();
    if (!bundleOrg.equals(cmd.orgId())) throw new ApiError(403, "FORBIDDEN", "Different organisation");

    // Tenant isolation on the need too: the caller's org must own the pledge (need).
    var pledge = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.pledge(cmd.needId())).consistentRead(true).build()).item();
    if (pledge != null && !pledge.isEmpty() && !cmd.orgId().equals(pledge.get("orgId").s()))
      throw new ApiError(403, "FORBIDDEN", "Different organisation");
    ItemMatch.check(alloc, pledge);

    // Tenant isolation on the volunteer too: the VOL record must exist and belong to the caller's org.
    var volRec = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.vol(cmd.volunteerId())).consistentRead(true).build()).item();
    if (volRec == null || volRec.isEmpty()) {
      throw new ApiError(409, "VOLUNTEER_NOT_READY",
          "Volunteer claim profile is not initialized yet. Ask an Admin to edit and save your VOLUNTEER role.");
    }
    if (volRec.get("orgId") != null && !cmd.orgId().equals(volRec.get("orgId").s()))
      throw new ApiError(403, "FORBIDDEN", "Different organisation");

    int bundleQty = Integer.parseInt(alloc.get("qtyTotal").n());
    int want = cmd.qtyMin() > 0 ? cmd.qtyMin() : bundleQty;
    int pledgeQty = Math.max(1, Math.min(bundleQty, want));

    String runId = "run_" + Ulid.next();
    Instant now = Instant.now();
    Instant lease = now.plus(leaseMinutes, ChronoUnit.MINUTES);

    var tx = TransactWriteItemsRequest.builder().transactItems(
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.alloc(cmd.bundleId()))
        // REMOVE GSI3 keys drops this bundle off the available-bundles board atomically with the claim.
        .updateExpression("SET #s = :claimed, runId = :run, #v = #v + :one REMOVE GSI3PK, GSI3SK")
        .conditionExpression("#s = :available")
        .expressionAttributeNames(Map.of("#s", "status", "#v", "version"))
        .expressionAttributeValues(Map.of(":claimed", s("CLAIMED"), ":available", s("AVAILABLE"),
            ":run", s(runId), ":one", n(1)))
        .build()).build(),
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.pledge(cmd.needId()))
        .updateExpression("SET pledged = pledged + :q, remaining = remaining - :q, #v = #v + :one")
        .conditionExpression("#s = :open AND remaining >= :q AND orgId = :org")
        .expressionAttributeNames(Map.of("#s", "status", "#v", "version"))
        .expressionAttributeValues(Map.of(":q", n(pledgeQty), ":open", s("OPEN"), ":one", n(1), ":org", s(cmd.orgId())))
        .build()).build(),
      TransactWriteItem.builder().update(Update.builder().tableName(table)
        .key(RunsKeys.vol(cmd.volunteerId()))
        .updateExpression("SET activeClaims = activeClaims + :one")
        .conditionExpression("activeClaims < maxClaims AND orgId = :vorg")
        .expressionAttributeValues(Map.of(":one", n(1), ":vorg", s(cmd.orgId())))
        .build()).build(),
      TransactWriteItem.builder().put(Put.builder().tableName(table)
        .item(Map.ofEntries(
          Map.entry("PK", s("RUN#" + runId)), Map.entry("SK", s("META")),
          Map.entry("orgId", s(bundleOrg)), Map.entry("cityId", s(cmd.cityId())),
          Map.entry("volunteerId", s(cmd.volunteerId())),
          Map.entry("bundleId", s(cmd.bundleId())), Map.entry("needId", s(cmd.needId())),
          Map.entry("qty", n(pledgeQty)), Map.entry("state", s("CLAIMED")),
          Map.entry("leaseExpiresAt", s(lease.toString())),
          Map.entry("pickupCodeHash", s(PickupCode.hash(PickupCode.generate(), runId))),
          Map.entry("GSI1PK", s("VOL#" + cmd.volunteerId())), Map.entry("GSI1SK", s("CLAIMED#" + now)),
          Map.entry("GSI2PK", s("NEED#" + cmd.needId())), Map.entry("GSI2SK", s("CLAIMED")),
          Map.entry("createdAt", s(now.toString())), Map.entry("updatedAt", s(now.toString())),
          Map.entry("version", n(1)), Map.entry("lastEvent", s("RunClaimed")),
          Map.entry("lastEventData", s(EventJson.data(Map.of(
              "type", "RunClaimed", "runId", runId, "bundleId", cmd.bundleId(), "needId", cmd.needId(),
              "volunteerId", cmd.volunteerId(), "qty", pledgeQty, "orgId", bundleOrg,
              "leaseExpiresAt", lease.toString()))))))
        .conditionExpression("attribute_not_exists(PK)")
        .build()).build()
    ).build();

    try {
      ddb.transactWriteItems(tx);
    } catch (TransactionCanceledException e) {
      String code = ConflictMapper.code(e.cancellationReasons());
      String msg = "Claim conflict";
      if ("CLAIM_LIMIT_REACHED".equals(code)) {
        int cur = volRec.get("activeClaims") != null ? Integer.parseInt(volRec.get("activeClaims").n()) : 0;
        int max = volRec.get("maxClaims") != null ? Integer.parseInt(volRec.get("maxClaims").n()) : 0;
        msg = "Active claim limit reached (" + cur + "/" + max
            + "). Deliver, release, or return an active run first, or ask an Admin to adjust your limit.";
      }
      throw new ApiError(409, code, msg);
    }
    scheduler.scheduleExpiry(runId, lease);
    return new ClaimResult(runId, "CLAIMED", lease.toString());
  }
}
