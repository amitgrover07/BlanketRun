package org.blanketrun.runs;
import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.blanketrun.common.ApiError;
import org.blanketrun.common.Auth;
import org.blanketrun.common.Emf;
import org.blanketrun.common.Http;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.scheduler.SchedulerClient;

/** POST /runs/claims — HTTP adapter over {@link ClaimService}. orgId/userId come from the JWT, not the body. */
public class ClaimLambda implements RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {
  private static final ObjectMapper JSON = new ObjectMapper();
  private final ClaimService service;

  record Body(String bundleId, String needId, int qtyMin) {}

  public ClaimLambda(ClaimService service) { this.service = service; }

  // Lambda entry: build from environment. The lease scheduler is real when the scheduler env is
  // present (deployed), and a no-op otherwise (local sim / tests that don't exercise expiry).
  public ClaimLambda() {
    DynamoDbClient ddb = DynamoDbClient.builder().httpClient(UrlConnectionHttpClient.create()).build();
    int lease = Integer.parseInt(System.getenv().getOrDefault("LEASE_MINUTES", "60"));
    this.service = new ClaimService(ddb, System.getenv("RUNS_TABLE"), lease, buildScheduler());
  }

  private static LeaseScheduler buildScheduler() {
    String group = System.getenv("SCHEDULE_GROUP");
    String fnArn = System.getenv("EXPIRE_FN_ARN");
    String roleArn = System.getenv("SCHEDULER_ROLE_ARN");
    if (group == null || fnArn == null || roleArn == null) return new NoopLeaseScheduler();
    return new EventBridgeLeaseScheduler(
        SchedulerClient.builder().httpClient(UrlConnectionHttpClient.create()).build(),
        group, fnArn, roleArn);
  }

  @Override
  public APIGatewayProxyResponseEvent handleRequest(APIGatewayProxyRequestEvent req, Context ctx) {
    try {
      var claims = Auth.claims(req);
      Auth.requireGroup(claims, "VOLUNTEER");
      Auth.requireApproved(claims);
      String userId = Auth.sub(claims);
      String orgId = Auth.orgId(claims);
      Body b = JSON.readValue(req.getBody(), Body.class);
      var res = service.claim(new ClaimCommand(b.bundleId(), b.needId(), userId, orgId,
          Auth.cityId(claims), b.qtyMin()));
      Emf.count("BlanketRun", "ClaimSucceeded", 1);
      return Http.json(201, res);
    } catch (ApiError e) {
      // A 409 is the single-winner race losing the bundle — a healthy outcome, but the conflict rate
      // is a guardrail signal (dashboard: success vs conflict).
      if (e.status == 409) Emf.count("BlanketRun", "ClaimConflict", 1);
      return Http.fromError(e);
    } catch (Exception e) {
      return Http.problem(500, "INTERNAL", "Something went wrong");
    }
  }
}
