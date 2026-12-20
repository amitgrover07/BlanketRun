package org.blanketrun.runs;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.time.Instant;
import java.util.*;

/**
 * Nightly data-integrity backstop (impl-guide 03 §16, guardrail G1):
 *  - expires any CLAIMED run whose lease is overdue (covers a missed EventBridge schedule);
 *  - flags any bundle with more than one active run (a double-claim must never exist).
 */
public class ReconciliationService {
  public record Report(int expired, List<String> integrityViolations, List<String> failed) {}

  private final DynamoDbClient ddb;
  private final String table;
  private final ExpireService expireService;

  public ReconciliationService(DynamoDbClient ddb, String table, ExpireService expireService) {
    this.ddb = ddb; this.table = table; this.expireService = expireService;
  }

  public Report reconcile(Instant now) {
    var runs = scanRuns();

    // Pass 1 — DETECT from the scanned snapshot only. Remediation must not affect this count,
    // or an overdue lease on one of two active runs for the same bundle could mask a real
    // double-claim. A bundle with >1 active (CLAIMED/PICKED_UP) run is always flagged.
    var activePerBundle = new HashMap<String, Integer>();
    for (var run : runs) {
      String state = run.get("state").s();
      if ("CLAIMED".equals(state) || "PICKED_UP".equals(state) || "REDIRECTED".equals(state)) {
        activePerBundle.merge(run.get("bundleId").s(), 1, Integer::sum);
      }
    }
    var violations = new ArrayList<String>();
    activePerBundle.forEach((bundle, count) -> { if (count > 1) violations.add(bundle); });

    // Pass 1b — PLEDGE arithmetic drift (architecture §6.5): remaining must equal
    // max(0, requested − pledged − received) for every pledge (over-receipts clamp at 0).
    for (var p : scanPledges()) {
      int requested = Integer.parseInt(p.get("requested").n());
      int pledged = Integer.parseInt(p.get("pledged").n());
      int received = Integer.parseInt(p.get("received").n());
      int remaining = Integer.parseInt(p.get("remaining").n());
      int expectedRemaining = Math.max(0, requested - pledged - received);
      if (remaining != expectedRemaining || pledged < 0 || remaining < 0) {
        violations.add(p.get("PK").s());   // "PLEDGE#<needId>"
      }
    }

    // Pass 2 — REMEDIATE overdue leases (conditional expiry is a no-op if already picked up).
    // Isolate failures per run: ExpireService rethrows transient tx conflicts/throttling (so the
    // live ExpireFn path retries), but here a single bad run must NOT abort the whole sweep — record
    // it and press on, so the remaining overdue leases still get expired this cycle.
    int expired = 0;
    var failed = new ArrayList<String>();
    for (var run : runs) {
      if (!"CLAIMED".equals(run.get("state").s())) continue;
      var lease = run.get("leaseExpiresAt");
      if (lease != null && Instant.parse(lease.s()).isBefore(now)) {
        String runId = run.get("PK").s().substring("RUN#".length());
        try {
          if (expireService.expire(runId)) expired++;
        } catch (DynamoDbException e) {
          failed.add(runId);
        }
      }
    }

    return new Report(expired, violations, failed);
  }

  private List<Map<String, AttributeValue>> scanPledges() { return scanPrefix("PLEDGE#"); }

  private List<Map<String, AttributeValue>> scanRuns() { return scanPrefix("RUN#"); }

  private List<Map<String, AttributeValue>> scanPrefix(String pkPrefix) {
    var out = new ArrayList<Map<String, AttributeValue>>();
    Map<String, AttributeValue> last = null;
    do {
      var res = ddb.scan(ScanRequest.builder().tableName(table)
          .filterExpression("begins_with(PK, :r) AND SK = :m")
          .expressionAttributeValues(Map.of(":r", AttributeValue.fromS(pkPrefix), ":m", AttributeValue.fromS("META")))
          .exclusiveStartKey(last).build());
      out.addAll(res.items());
      last = res.hasLastEvaluatedKey() ? res.lastEvaluatedKey() : null;
    } while (last != null);
    return out;
  }
}
