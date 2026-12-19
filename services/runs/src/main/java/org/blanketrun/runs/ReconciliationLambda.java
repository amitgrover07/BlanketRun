package org.blanketrun.runs;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.ScheduledEvent;
import org.blanketrun.common.Emf;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.time.Instant;

/**
 * Scheduled backstop (arch §7 "self-healing"). Runs on a fixed cadence and:
 *  - expires any run whose lease elapsed but whose one-time schedule never fired (e.g. a claim that
 *    committed but failed to create its EventBridge schedule, or a lost scheduler invocation), and
 *  - reports pledge accounting integrity violations for alerting.
 * This is the durable safety net behind {@link EventBridgeLeaseScheduler}'s best-effort scheduling.
 */
public class ReconciliationLambda implements RequestHandler<ScheduledEvent, String> {
  private final ReconciliationService service;

  public ReconciliationLambda(ReconciliationService service) { this.service = service; }

  public ReconciliationLambda() {
    DynamoDbClient ddb = DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    String table = System.getenv("RUNS_TABLE");
    this.service = new ReconciliationService(ddb, table, new ExpireService(ddb, table));
  }

  @Override
  public String handleRequest(ScheduledEvent event, Context ctx) {
    var report = service.reconcile(Instant.now());
    // Feed the G1 guardrail metric/alarm every cycle (0 keeps the metric live without alarming).
    Emf.count("BlanketRun", "IntegrityViolation", report.integrityViolations().size());
    if (ctx != null && !report.integrityViolations().isEmpty()) {
      // Surfaced to CloudWatch Logs; the observability stack alarms on this log pattern.
      ctx.getLogger().log("INTEGRITY_VIOLATION count=" + report.integrityViolations().size()
          + " ids=" + report.integrityViolations());
    }
    if (ctx != null && !report.failed().isEmpty()) {
      // Runs that threw during expiry (transient conflict / inconsistent state); retried next cycle.
      ctx.getLogger().log("RECONCILE_EXPIRE_FAILED count=" + report.failed().size()
          + " ids=" + report.failed());
    }
    return "expired=" + report.expired()
        + " violations=" + report.integrityViolations().size()
        + " failed=" + report.failed().size();
  }
}
