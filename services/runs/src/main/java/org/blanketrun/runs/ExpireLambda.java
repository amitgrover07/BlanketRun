package org.blanketrun.runs;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

import java.util.Map;

/**
 * EventBridge Scheduler target — expires a claim whose lease elapsed and releases its bundle/pledge
 * back (via {@link ExpireService}). Input payload: {@code {"runId": "..."}}. Returns a terminal
 * string only for logs: NOOP means the run already moved on (delivered/released/redirected), which
 * is the expected outcome for the common case where the volunteer completed in time.
 */
public class ExpireLambda implements RequestHandler<Map<String, String>, String> {
  private final ExpireService service;

  public ExpireLambda(ExpireService service) { this.service = service; }

  public ExpireLambda() {
    DynamoDbClient ddb = DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    this.service = new ExpireService(ddb, System.getenv("RUNS_TABLE"));
  }

  @Override
  public String handleRequest(Map<String, String> in, Context ctx) {
    String runId = in == null ? null : in.get("runId");
    if (runId == null || runId.isBlank()) return "NO_RUN_ID";
    return service.expire(runId) ? "EXPIRED" : "NOOP";
  }
}
