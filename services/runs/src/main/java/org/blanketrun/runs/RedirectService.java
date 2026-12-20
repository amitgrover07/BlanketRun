package org.blanketrun.runs;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.EventJson;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.util.Map;
import static org.blanketrun.common.Av.*;

/**
 * Mid-route redirect write (architecture §7 last step; lifecycle §14.2 -> REDIRECTED).
 * Atomically moves a run's pledge from its current need to a new one.
 *
 * Authorization: only the run's own volunteer, acting within the run's org, may redirect it.
 * (Coordinator-role override is deferred to the API/auth slice.)
 */
public class RedirectService {
  private final DynamoDbClient ddb;
  private final String table;
  public RedirectService(DynamoDbClient ddb, String table) { this.ddb = ddb; this.table = table; }

  public void redirect(String actorId, String actorOrgId, String runId, String newNeedId, int qtyMin) {
    var run = ddb.getItem(GetItemRequest.builder().tableName(table)
        .key(RunsKeys.run(runId)).consistentRead(true).build()).item();
    if (run == null || run.isEmpty()) throw new ApiError(404, "RUN_NOT_FOUND", "Run not found");

    String state = run.get("state").s();
    // Redirect only after pickup (PICKED_UP or an already REDIRECTED run whose 2nd target also changed);
    // redirecting a CLAIMED run would let CLAIMED -> REDIRECTED -> DELIVERED bypass physical pickup.
    if (!"PICKED_UP".equals(state) && !"REDIRECTED".equals(state))
      throw new ApiError(409, "RUN_NOT_REDIRECTABLE", "Run must be picked up before redirecting");

    String volunteerId = run.get("volunteerId").s();
    String orgId = run.get("orgId").s();
    // Only the owning volunteer, within the run's org, may redirect.
    if (!volunteerId.equals(actorId) || !orgId.equals(actorOrgId))
      throw new ApiError(403, "FORBIDDEN", "Not your run");

    String oldNeedId = run.get("needId").s();
    if (oldNeedId.equals(newNeedId))
      throw new ApiError(400, "SAME_NEED", "Run is already assigned to that need");
    var bundleAttr = run.get("bundleId");
    if (bundleAttr != null && bundleAttr.s() != null) {
      var alloc = ddb.getItem(GetItemRequest.builder().tableName(table)
          .key(RunsKeys.alloc(bundleAttr.s())).consistentRead(true).build()).item();
      var newPledge = ddb.getItem(GetItemRequest.builder().tableName(table)
          .key(RunsKeys.pledge(newNeedId)).consistentRead(true).build()).item();
      ItemMatch.check(alloc, newPledge);
    }
    int runQty = Integer.parseInt(run.get("qty").n());
    if (qtyMin > 0 && qtyMin < runQty)
      throw new ApiError(400, "PARTIAL_REDIRECT_UNSUPPORTED", "Split/partial redirect not supported yet");
    int q = runQty;
    int ver = Integer.parseInt(run.get("version").n());

    for (int attempt = 0; attempt < PledgeRelease.MAX_CAS_RETRIES; attempt++) {
      var oldRelease = PledgeRelease.buildReleaseUpdate(ddb, table, oldNeedId, q);
      if (oldRelease == null)
        throw new ApiError(409, "REDIRECT_TARGET_UNAVAILABLE", "Current pledge record missing");
      var tx = TransactWriteItemsRequest.builder().transactItems(
        // 1) release from the old need (CAS-guarded so receipt-consumed pledged never goes negative)
        oldRelease,
        // 2) pledge against the new need (must be open, have room, same org)
        TransactWriteItem.builder().update(Update.builder().tableName(table)
          .key(RunsKeys.pledge(newNeedId))
          .updateExpression("SET pledged = pledged + :q, remaining = remaining - :q")
          .conditionExpression("#s = :open AND remaining >= :q AND orgId = :org")
          .expressionAttributeNames(Map.of("#s", "status"))
          .expressionAttributeValues(Map.of(":q", n(q), ":open", s("OPEN"), ":org", s(orgId)))
          .build()).build(),
        // 3) point the run at the new need — conditioned on exactly the state we read
        TransactWriteItem.builder().update(Update.builder().tableName(table)
          .key(RunsKeys.run(runId))
          .updateExpression("SET needId = :new, GSI2PK = :g2, #st = :red, version = version + :one, "
              + "updatedAt = :now, lastEvent = :le, lastEventData = :led")
          .conditionExpression("#st = :state AND needId = :old AND volunteerId = :actor AND version = :ver")
          .expressionAttributeNames(Map.of("#st", "state"))
          .expressionAttributeValues(Map.ofEntries(
              Map.entry(":new", s(newNeedId)), Map.entry(":g2", s("NEED#" + newNeedId)),
              Map.entry(":red", s("REDIRECTED")), Map.entry(":state", s(state)),
              Map.entry(":old", s(oldNeedId)), Map.entry(":actor", s(actorId)),
              Map.entry(":ver", n(ver)), Map.entry(":one", n(1)),
              Map.entry(":now", s(java.time.Instant.now().toString())),
              Map.entry(":le", s("RunRedirected")),
              Map.entry(":led", s(EventJson.data(Map.of("type", "RunRedirected", "runId", runId,
                  "fromNeedId", oldNeedId, "toNeedId", newNeedId, "qty", q, "orgId", orgId))))))
          .build()).build()
      ).build();

      try {
        ddb.transactWriteItems(tx);
        return;
      } catch (TransactionCanceledException e) {
        if (PledgeRelease.isOnlyItemConditionalFailure(e, 0)) {
          continue;   // concurrent old-pledge update -> re-read and retry
        }
        throw new ApiError(409, "REDIRECT_TARGET_UNAVAILABLE", "Redirect target need is unavailable or the run changed");
      }
    }
    throw new ApiError(409, "REDIRECT_TARGET_UNAVAILABLE", "Redirect target need is unavailable or the run changed");
  }
}
