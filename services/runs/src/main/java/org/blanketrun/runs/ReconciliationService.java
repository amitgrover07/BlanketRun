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
  public record Report(int expired, List<String> integrityViolations) {}

  private final DynamoDbClient ddb;
  private final String table;
  private final ExpireService expireService;

  public ReconciliationService(DynamoDbClient ddb, String table, ExpireService expireService) {
    this.ddb = ddb; this.table = table; this.expireService = expireService;
  }

  public Report reconcile(Instant now) {
    var runs = scanRuns();
    int expired = 0;
    var activePerBundle = new HashMap<String, Integer>();

    for (var run : runs) {
      String state = run.get("state").s();
      boolean active = "CLAIMED".equals(state) || "PICKED_UP".equals(state);
      if (!active) continue;

      if ("CLAIMED".equals(state)) {
        var lease = run.get("leaseExpiresAt");
        if (lease != null && Instant.parse(lease.s()).isBefore(now)) {
          String runId = run.get("PK").s().substring("RUN#".length());
          if (expireService.expire(runId)) { expired++; continue; }  // expired -> no longer active
        }
      }
      activePerBundle.merge(run.get("bundleId").s(), 1, Integer::sum);
    }

    var violations = new ArrayList<String>();
    activePerBundle.forEach((bundle, count) -> { if (count > 1) violations.add(bundle); });
    return new Report(expired, violations);
  }

  private List<Map<String, AttributeValue>> scanRuns() {
    var out = new ArrayList<Map<String, AttributeValue>>();
    Map<String, AttributeValue> last = null;
    do {
      var res = ddb.scan(ScanRequest.builder().tableName(table)
          .filterExpression("begins_with(PK, :r) AND SK = :m")
          .expressionAttributeValues(Map.of(":r", AttributeValue.fromS("RUN#"), ":m", AttributeValue.fromS("META")))
          .exclusiveStartKey(last).build());
      out.addAll(res.items());
      last = res.hasLastEvaluatedKey() ? res.lastEvaluatedKey() : null;
    } while (last != null);
    return out;
  }
}
